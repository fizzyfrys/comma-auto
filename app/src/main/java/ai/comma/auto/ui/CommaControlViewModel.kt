package ai.comma.auto.ui

import ai.comma.auto.device.Autostart
import ai.comma.auto.device.CarState
import ai.comma.auto.device.DeviceAction
import ai.comma.auto.device.DeviceInfo
import ai.comma.auto.device.DeviceOutcome
import ai.comma.auto.device.DeviceProblem
import ai.comma.auto.device.HostKey
import ai.comma.auto.device.DeviceTools
import ai.comma.auto.device.NetworkInfo
import ai.comma.auto.device.StreamerInfo
import ai.comma.auto.device.UpdateResult
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.webrtc.RequestSigner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.security.ProviderException

/** Where the guided setup is. The main button always offers the next step. */
enum class SetupStep { ADD_ADDRESS, CREATE_KEY, CONNECT, UPDATE, START, AUTOSTART, DONE }

data class CommaControlState(
    val host: String? = null,
    /** False while the phone's key store is still being read. */
    val keyLoaded: Boolean = false,
    val publicKey: String? = null,
    val keyFailed: Boolean = false,
    val trusted: Boolean = false,
    val running: DeviceAction? = null,
    /** What the comma last said. Forgotten as soon as it may no longer be true. */
    val info: DeviceInfo? = null,
    /** Null until asked. Forgotten together with [info]. */
    val network: NetworkInfo? = null,
    /** The last finished action with its result, until the screen has dealt with it. */
    val finished: Pair<DeviceAction, DeviceOutcome>? = null,
    val pairing: Pairing? = null,
    /** The last action also made this phone use the comma's private network. */
    val usesNetwork: Boolean = false,
    /** Do not offer the update again on this visit, so that it cannot block starting the script that is there. */
    val updateFailed: Boolean = false,
    /** Autostart was on when last seen, and nobody turned it off from this phone. */
    val autostartWanted: Boolean = false,
) {
    enum class Pairing { PAIRED, ALREADY_PAIRED, ASK }

    val step: SetupStep
        get() = when {
            host == null -> SetupStep.ADD_ADDRESS
            publicKey == null -> SetupStep.CREATE_KEY
            info == null -> SetupStep.CONNECT
            info.streamer?.installed == true && !info.streamer.matchesApp && !updateFailed -> SetupStep.UPDATE
            info.streamer?.running != true -> SetupStep.START
            autostartGone -> SetupStep.AUTOSTART
            else -> SetupStep.DONE
        }

    /** Another openpilot version replaces the comma's startup file, and autostart with it. */
    val autostartGone: Boolean get() = autostartWanted && info?.streamer?.autostart == Autostart.OFF

    /** The comma checks this again itself; here it only decides which buttons can be pressed. */
    val canChange: Boolean get() = running == null && info?.car == CarState.PARKED
}

/** Keeps a running action alive while the screen rotates. Closing the screen cancels it. */
class CommaControlViewModel(private val orchestrator: CommaConnectionOrchestrator, private val tools: DeviceTools) : ViewModel() {
    private var job: Job? = null
    private var keyJob: Job? = null

    private val mutableState = MutableStateFlow(
        CommaControlState(host = orchestrator.knownHost(), autostartWanted = orchestrator.settingsRepo.autostartWanted),
    )
    val state: StateFlow<CommaControlState> = mutableState

    /** Reads the comma's state again on every visit, but only if the user connected to it before. */
    fun onShown() {
        mutableState.update { it.copy(host = orchestrator.knownHost()) }
        viewModelScope.launch {
            loadKeys()
            val now = state.value
            if (now.info == null && now.host != null && now.publicKey != null && now.trusted) run(DeviceAction.ReadInfo)
        }
    }

    /** The car may drive off while nobody looks, so nothing read before counts afterwards. */
    fun onHidden() = mutableState.update { if (it.running == null) it.copy(info = null, network = null) else it }

    /** Kept as the last known address, not as a fixed one: a fixed one stops the app from finding the comma over another connection. */
    fun useAddress(host: String) {
        if (host.isBlank()) return
        orchestrator.updateSettings { it.copy(lastKnownHost = host) }
        onShown()
    }

    fun createKey() {
        if (keyJob?.isActive == true) return
        keyJob = viewModelScope.launch {
            val created = withContext(Dispatchers.IO) {
                try {
                    tools.keys.createKey()
                    true
                } catch (_: GeneralSecurityException) {
                    false
                } catch (_: ProviderException) {
                    false // how Android reports most problems with its key store
                }
            }
            mutableState.update { it.copy(keyFailed = !created) }
            loadKeys()
        }
    }

    fun deleteKey() = changeKeys { tools.keys.deleteKey() }

    fun forgetComma() = changeKeys {
        tools.keys.forgetComma()
        orchestrator.settingsRepo.autostartWanted = false
    }

    /** Call only after the user confirmed the fingerprint. */
    fun trust(key: HostKey, thenRun: DeviceAction) {
        viewModelScope.launch {
            val trusted = withContext(Dispatchers.IO) { tools.control.trust(key) }
            loadKeys()
            if (trusted) run(thenRun)
        }
    }

    fun run(action: DeviceAction) {
        val now = state.value
        val host = now.host ?: return
        if (now.running != null || (action.changesDevice && !now.canChange)) return
        mutableState.update { it.copy(running = action, finished = null, pairing = null, usesNetwork = false) }
        job = viewModelScope.launch {
            try {
                val outcome = tools.control.run(host, action)
                val pairing = outcome.accessKey?.let { pair(action, it.value) }
                val joins = outcome.networkLogin?.let(orchestrator::usePrivateNetwork) == true
                rememberAutostart(action, outcome)
                mutableState.update {
                    val info = infoAfter(it.info, outcome)
                    val network = when (outcome) {
                        is DeviceOutcome.Info -> outcome.info.network
                        is DeviceOutcome.Network -> outcome.info
                        is DeviceOutcome.Streamer -> outcome.network ?: it.network
                        is DeviceOutcome.Updated -> outcome.now.network ?: it.network
                        else -> it.network
                    }
                    it.copy(
                        running = null,
                        info = info,
                        network = network.takeIf { info != null },
                        finished = action to outcome,
                        pairing = pairing,
                        usesNetwork = joins,
                        updateFailed = it.updateFailed || (action == DeviceAction.UpdateStreamer && isFailure(outcome)),
                        autostartWanted = orchestrator.settingsRepo.autostartWanted,
                    )
                }
            } catch (e: CancellationException) {
                // The comma may still finish what it was told
                val unsure = action to DeviceOutcome.Failed(DeviceProblem.INTERRUPTED)
                mutableState.update { it.copy(running = null, info = null, network = null, finished = unsure.takeIf { action.changesDevice }) }
                throw e
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun finishedHandled() = mutableState.update { it.copy(finished = null, pairing = null) }

    fun usePairingKey(key: String) {
        orchestrator.updateSettings(forceReconnect = true) { it.copy(accessKey = key, demoMode = false) }
    }

    /** A key made just now, or the first one ever, is saved without asking. Replacing another one is up to the user. */
    private fun pair(action: DeviceAction, key: String): CommaControlState.Pairing {
        val saved = RequestSigner.normalizeKey(orchestrator.currentSettings().accessKey)
        return when {
            saved == RequestSigner.normalizeKey(key) -> CommaControlState.Pairing.ALREADY_PAIRED
            saved.isEmpty() || action == DeviceAction.NewKey -> {
                usePairingKey(key)
                CommaControlState.Pairing.PAIRED
            }
            else -> CommaControlState.Pairing.ASK
        }
    }

    private fun isFailure(outcome: DeviceOutcome): Boolean =
        outcome is DeviceOutcome.Failed || (outcome is DeviceOutcome.Updated && outcome.result != UpdateResult.DONE)

    private fun rememberAutostart(action: DeviceAction, outcome: DeviceOutcome) {
        val seen: StreamerInfo = when (outcome) {
            is DeviceOutcome.Info -> outcome.info.streamer
            is DeviceOutcome.Streamer -> outcome.info
            is DeviceOutcome.Updated -> outcome.now.info
            else -> null
        } ?: return
        when {
            seen.autostart != Autostart.OFF -> orchestrator.settingsRepo.autostartWanted = true
            action == DeviceAction.SetAutostart(false) -> orchestrator.settingsRepo.autostartWanted = false
        }
    }

    private fun infoAfter(old: DeviceInfo?, outcome: DeviceOutcome): DeviceInfo? = when (outcome) {
        is DeviceOutcome.Info -> outcome.info
        is DeviceOutcome.Streamer -> old?.copy(streamer = outcome.info)
        is DeviceOutcome.Updated -> old?.copy(streamer = outcome.now.info)
        is DeviceOutcome.SettingChanged -> old?.copy(settings = old.settings + (outcome.setting to outcome.on))
        is DeviceOutcome.Update -> old?.copy(update = outcome.info)
        is DeviceOutcome.Network -> old
        is DeviceOutcome.NotParked -> old?.copy(car = outcome.car)
        is DeviceOutcome.Failed -> old.takeIf {
            outcome.problem == DeviceProblem.STREAMER_REFUSED || outcome.problem == DeviceProblem.UPDATER_OFF
        }
        // After these the comma is restarting or changing networks, or not known to be the right one
        DeviceOutcome.NetworkSwitching, DeviceOutcome.Rebooting, is DeviceOutcome.ConfirmComma, is DeviceOutcome.DifferentComma -> null
    }

    private fun changeKeys(change: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { change() }
            mutableState.update { it.copy(info = null, network = null, autostartWanted = orchestrator.settingsRepo.autostartWanted) }
            loadKeys()
        }
    }

    private suspend fun loadKeys() {
        val (publicKey, trusted) = withContext(Dispatchers.IO) { tools.keys.publicKey to (tools.keys.trustedComma != null) }
        mutableState.update { it.copy(keyLoaded = true, publicKey = publicKey, trusted = trusted) }
    }
}
