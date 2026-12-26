package ai.comma.auto.ui

import ai.comma.auto.BuildConfig
import ai.comma.auto.R
import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.DemoScenario
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.service.CommaSettings
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** A short list of sections. One at a time opens in place of the list. */
internal class SettingsTab(private val shell: PhoneShell, private val onSectionChanged: () -> Unit) {
    enum class Section(@IdRes val row: Int, @IdRes val content: Int, @StringRes val title: Int) {
        DISPLAY(R.id.rowDisplay, R.id.sectionDisplay, R.string.settings_display),
        SOUNDS(R.id.rowSounds, R.id.sectionSounds, R.string.settings_sounds),
        RECORDING(R.id.rowRecording, R.id.sectionRecording, R.string.settings_recording),
        UNITS(R.id.rowUnits, R.id.sectionUnits, R.string.settings_units),
        PRIVACY(R.id.rowPrivacy, R.id.sectionPrivacy, R.string.settings_privacy),
        BACKUP(R.id.rowBackup, R.id.sectionBackup, R.string.settings_backup),
        HELP(R.id.rowHelp, R.id.sectionHelp, R.string.settings_help),
    }

    private val activity = shell.activity
    private val orchestrator = shell.orchestrator
    private val backup = SettingsBackup(shell)

    private val list: View = activity.findViewById(R.id.settingsList)
    private val sectionPage: View = activity.findViewById(R.id.settingsSection)
    private val txtTitle: TextView = activity.findViewById(R.id.txtSettingsTitle)

    private val btnStyle: MaterialButton = activity.findViewById(R.id.btnStyle)
    private val btnSpeedWarning: MaterialButton = activity.findViewById(R.id.btnOverspeedTolerance)
    private val btnStorageLimit: MaterialButton = activity.findViewById(R.id.btnStorageLimit)
    private val btnDemoScenario: MaterialButton = activity.findViewById(R.id.btnDemoScenario)
    private val switchDemo: View = activity.findViewById(R.id.switchDemoMode)
    private val txtDiagnostics: TextView = activity.findViewById(R.id.diagnosticsSummary)
    private val txtLog: TextView = activity.findViewById(R.id.connectionLogText)

    private var shown: CommaSettings? = null

    var openSection: Section? = null
        private set

    private val switches = listOf(
        switch(R.id.switchBadges, { it.showTelemetryBadges }) { s, on -> s.copy(showTelemetryBadges = on) },
        switch(R.id.switchAutoOpenLive, { it.autoOpenLiveView }) { s, on -> s.copy(autoOpenLiveView = on) },
        switch(R.id.switchSpokenNav, { it.spokenNavGuidance }) { s, on -> s.copy(spokenNavGuidance = on) },
        switch(R.id.switchAutoRecord, { it.autoRecordOnDrive }) { s, on -> s.copy(autoRecordOnDrive = on) },
        switch(R.id.switchDashcamLoop, { it.dashcamLoopBuffer }) { s, on -> s.copy(dashcamLoopBuffer = on) },
        switch(R.id.switchAutoStarEvent, { it.autoStarOnEvent }) { s, on -> s.copy(autoStarOnEvent = on) },
        switch(R.id.switchMetric, { it.isMetric }) { s, on -> s.copy(isMetric = on) },
        switch(R.id.switchVehicleLocation, { it.vehicleLocationEnabled }) { s, on -> s.copy(vehicleLocationEnabled = on) },
        switch(R.id.switchDemoMode, { it.demoMode }) { s, on -> s.copy(demoMode = on) },
    )

    private val choices = listOf(
        choice(R.id.btnHudLayout, R.string.label_layout, HudLayout.entries, { it.hudLayout }, { it.labelRes }) { s, v ->
            s.copy(hudLayout = v)
        },
        choice(R.id.btnPathTheme, R.string.label_path, PathColorTheme.entries, { it.pathTheme }, { it.labelRes }) { s, v ->
            s.copy(pathTheme = v)
        },
        choice(R.id.btnLeadStyle, R.string.label_lead, LeadIndicatorStyle.entries, { it.leadIndicatorStyle }, { it.labelRes }) { s, v ->
            s.copy(leadIndicatorStyle = v)
        },
        choice(R.id.btnSpeedLimitStyle, R.string.label_sign, SpeedLimitStyle.entries, { it.speedLimitStyle }, { it.labelRes }) { s, v ->
            s.copy(speedLimitStyle = v)
        },
        choice(R.id.btnVideoScale, R.string.label_framing, VideoScaleMode.entries, { it.videoScaleMode }, { it.labelRes }, { it.helpRes }) { s, v ->
            s.copy(videoScaleMode = v)
        },
        choice(R.id.btnHudSize, R.string.label_hud_size, HudSize.entries, { it.hudSize }, { it.labelRes }, { it.helpRes }) { s, v ->
            s.copy(hudSize = v)
        },
        choice(R.id.btnDriverSide, R.string.label_driver_side, DriverSide.entries, { it.driverSide }, { it.labelRes }, { it.helpRes }) { s, v ->
            s.copy(driverSide = v)
        },
        choice(R.id.btnNightMode, R.string.label_night, NightMode.entries, { it.nightMode }, { it.labelRes }) { s, v ->
            s.copy(nightMode = v)
        },
        choice(R.id.btnGeneration, R.string.label_generation, OpenpilotGeneration.entries, { it.generation }, { it.labelRes }, { R.string.generation_help }) { s, v ->
            s.copy(generation = v)
        },
        choice(R.id.btnAudioCopilotMode, R.string.label_sounds, AudioCopilotMode.entries, { it.audioCopilotMode }, { it.labelRes }, { it.helpRes }) { s, v ->
            s.copy(audioCopilotMode = v)
        },
        choice(R.id.btnClockMode, R.string.label_clock, ClockMode.entries, { it.clockMode }, { it.labelRes }) { s, v ->
            s.copy(clockMode = v)
        },
        choice(R.id.btnDemoScenario, R.string.label_demo_scenario, DemoScenario.entries, { it.demoScenario }, { it.labelRes }) { s, v ->
            s.copy(demoScenario = v)
        },
    )

    private val btnCamera: MaterialButton = activity.findViewById(R.id.btnCameraMode)

    init {
        for (section in Section.entries) {
            activity.findViewById<View>(section.row).setOnClickListener { open(section) }
            ViewCompat.setAccessibilityPaneTitle(activity.findViewById(section.content), activity.getString(section.title))
        }
        activity.findViewById<View>(R.id.btnSettingsBack).setOnClickListener { open(null) }

        btnStyle.setOnClickListener {
            val current = orchestrator.currentSettings().matchingPreset()
            val hasCustom = current == null || orchestrator.settingsRepo.customStyle() != null
            val styles = if (hasCustom) HudPreset.entries + null else HudPreset.entries
            activity.showChoices(R.string.label_style, styles, current, { activity.getString(it?.labelRes ?: R.string.style_custom) }) {
                if (it == null) orchestrator.applyCustomStyle() else orchestrator.applyPreset(it)
                shell.refresh()
            }
        }
        activity.findViewById<View>(R.id.btnTestSound).setOnClickListener {
            activity.toast(if (orchestrator.playTestSound()) R.string.msg_test_sound else R.string.msg_test_sound_off)
        }
        btnCamera.setOnClickListener { activity.showCameraChoices(orchestrator) { shell.refresh() } }
        activity.findViewById<View>(R.id.btnHudSections).setOnClickListener { showHudSectionsDialog() }
        btnSpeedWarning.setOnClickListener {
            val settings = orchestrator.currentSettings()
            activity.showChoices(
                R.string.label_overspeed,
                SPEED_MARGINS.including(settings.overspeedTolerance),
                settings.overspeedTolerance,
                { speedMarginLabel(it, settings.isMetric) },
            ) { picked -> change { it.copy(overspeedTolerance = picked) } }
        }
        btnStorageLimit.setOnClickListener { activity.showStorageLimitChoices(orchestrator) { shell.refresh() } }
        activity.findViewById<View>(R.id.btnBackupShare).setOnClickListener { backup.share() }
        activity.findViewById<View>(R.id.btnBackupCopy).setOnClickListener { backup.copy() }
        activity.findViewById<View>(R.id.btnBackupRestore).setOnClickListener { backup.restore() }
        activity.findViewById<View>(R.id.btnInstallGuide).setOnClickListener {
            val guide = Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.install_guide_url)))
            runCatching { activity.startActivity(guide) }.onFailure { activity.toast(R.string.msg_no_browser) }
        }
        activity.findViewById<View>(R.id.btnExportBundle).setOnClickListener {
            activity.shareText(orchestrator.buildDiagnosticsBundle(), R.string.diagnostics_subject)
        }
        activity.findViewById<TextView>(R.id.txtVersion).text =
            activity.getString(R.string.version_fmt, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    }

    fun open(section: Section?) {
        openSection = section
        list.isVisible = section == null
        sectionPage.isVisible = section != null
        for (each in Section.entries) activity.findViewById<View>(each.content).isVisible = each == section
        section?.let { txtTitle.setText(it.title) }
        onSectionChanged()
    }

    fun refresh(snap: OpenpilotUiSnapshot, settings: CommaSettings) {
        val demo = orchestrator.demoControlsVisible()
        switchDemo.isVisible = demo
        btnDemoScenario.isVisible = demo
        if (openSection == Section.HELP) showDiagnostics(snap)
        if (settings == shown) return
        shown = settings

        switches.forEach { it(settings) }
        choices.forEach { it(settings) }
        val style = activity.getString(settings.matchingPreset()?.labelRes ?: R.string.style_custom)
        val sounds = activity.getString(settings.audioCopilotMode.labelRes)
        btnStyle.showSetting(R.string.label_style, style)
        btnCamera.showSetting(R.string.label_camera, activity.getString(settings.cameraMode.labelRes))
        btnSpeedWarning.showSetting(R.string.label_overspeed, speedMarginLabel(settings.overspeedTolerance, settings.isMetric))
        btnStorageLimit.showSetting(
            R.string.label_storage_limit,
            activity.getString(R.string.storage_limit_fmt, settings.recordingStorageLimitGb),
        )

        summary(Section.DISPLAY, activity.getString(R.string.settings_display_fmt, style))
        summary(Section.SOUNDS, activity.getString(R.string.setting_value_fmt, activity.getString(R.string.label_sounds), sounds))
        summary(
            Section.RECORDING,
            activity.getString(if (settings.dashcamLoopBuffer) R.string.settings_loop_on else R.string.settings_loop_off),
        )
        summary(
            Section.UNITS,
            activity.getString(if (settings.isMetric) R.string.unit_kmh else R.string.unit_mph) + " · " +
                activity.getString(settings.clockMode.labelRes),
        )
        summary(
            Section.PRIVACY,
            activity.getString(if (settings.vehicleLocationEnabled) R.string.settings_location_on else R.string.settings_location_off),
        )
        summary(Section.BACKUP, activity.getString(R.string.settings_backup_summary))
        summary(Section.HELP, activity.getString(R.string.settings_help_summary))
    }

    private fun summary(section: Section, text: String) =
        activity.findViewById<TextView>(section.row).showSummary(section.title, text)

    private fun change(transform: (CommaSettings) -> CommaSettings) {
        orchestrator.updateSettings(transform = transform)
        shell.refresh()
    }

    private fun switch(
        @IdRes id: Int,
        read: (CommaSettings) -> Boolean,
        write: (CommaSettings, Boolean) -> CommaSettings,
    ): (CommaSettings) -> Unit {
        val switch = SettingSwitch(activity.findViewById(id)) { on -> change { write(it, on) } }
        return { switch.show(read(it)) }
    }

    private fun <T> choice(
        @IdRes id: Int,
        @StringRes title: Int,
        options: List<T>,
        read: (CommaSettings) -> T,
        label: (T) -> Int,
        help: ((T) -> Int)? = null,
        write: (CommaSettings, T) -> CommaSettings,
    ): (CommaSettings) -> Unit {
        val row: TextView = activity.findViewById(id)
        row.setOnClickListener {
            activity.showChoices(
                title,
                options,
                read(orchestrator.currentSettings()),
                { activity.getString(label(it)) },
                help?.let { text -> { option: T -> activity.getString(text(option)) } },
            ) { picked -> change { write(it, picked) } }
        }
        return { row.showSetting(title, activity.getString(label(read(it)))) }
    }

    private fun speedMarginLabel(margin: Int, isMetric: Boolean): String = if (margin == 0) {
        activity.getString(R.string.overspeed_at_limit)
    } else {
        val unit = activity.getString(if (isMetric) R.string.unit_kmh else R.string.unit_mph)
        activity.getString(R.string.overspeed_over_fmt, margin, unit)
    }

    private fun showHudSectionsDialog() {
        val current = orchestrator.currentSettings().hudSections
        val checked = booleanArrayOf(
            current.showRoadName,
            current.showSpeedLimit,
            current.showTorqueBar,
            current.showConfidenceBall,
            current.showNavGuidance,
            current.showStatusBar,
            current.showGForceMeter,
            current.showCompass,
            current.showTripStrip,
            current.showSunnypilotHud,
            current.showBlendfulRibbon,
            current.showClosingTtc,
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.hud_sections_title)
            .setMultiChoiceItems(R.array.hud_section_labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.hud_sections_apply) { _, _ ->
                orchestrator.updateSettings { settings ->
                    settings.copy(
                        hudSections = settings.hudSections.copy(
                            showRoadName = checked[0],
                            showSpeedLimit = checked[1],
                            showTorqueBar = checked[2],
                            showConfidenceBall = checked[3],
                            showNavGuidance = checked[4],
                            showStatusBar = checked[5],
                            showGForceMeter = checked[6],
                            showCompass = checked[7],
                            showTripStrip = checked[8],
                            showSunnypilotHud = checked[9],
                            showBlendfulRibbon = checked[10],
                            showClosingTtc = checked[11],
                        ),
                    )
                }
                shell.refresh()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showDiagnostics(snap: OpenpilotUiSnapshot) {
        txtDiagnostics.setTextIfChanged(activity.diagnosticsLine(snap))
        txtLog.setTextIfChanged(
            if (snap.connectionLog.isEmpty()) {
                activity.getString(R.string.connection_log_waiting)
            } else {
                snap.connectionLog.joinToString("\n")
            },
        )
    }

    private companion object {
        val SPEED_MARGINS = listOf(0, 5, 10, 15)
    }
}
