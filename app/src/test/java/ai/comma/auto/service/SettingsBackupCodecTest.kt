package ai.comma.auto.service

import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.HudSectionVisibility
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsBackupCodecTest {

    @Test
    fun roundTripsSettingsPresetsSectionsHostsAndPlaces() {
        val originalSettings = CommaSettings(
            manualHost = "100.74.12.8",
            lastKnownHost = "192.168.43.1",
            port = 5002,
            autoDiscover = true,
            demoMode = false,
            isMetric = true,
            cameraMode = CameraMode.WIDE_ROAD,
            pathTheme = PathColorTheme.SUNNY_CYAN,
            showTelemetryBadges = false,
            displayProfile = CommaSettings.DISPLAY_WIDESCREEN_1280X720,
            hudLayout = HudLayout.DETAILED,
            nightMode = NightMode.ALWAYS,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
            videoScaleMode = VideoScaleMode.FULL_CAMERA,
            speedLimitStyle = SpeedLimitStyle.VIENNA_EU,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            clockMode = ClockMode.HOUR_24,
            hudSections = HudSectionVisibility(
                showRoadName = true,
                showSpeedLimit = true,
                showTorqueBar = false,
                showConfidenceBall = true,
                showNavGuidance = true,
                showStatusBar = true,
                showGForceMeter = true,
                showCompass = false,
                showTripStrip = true,
            ),
            autoOpenLiveView = true,
            autoRecordOnDrive = true,
            vehicleLocationEnabled = true,
            spokenNavGuidance = true,
            recordingStorageLimitGb = 8,
            activePreset = HudPreset.TELEMETRY_PRO,
            audioSafetyChimes = true,
            overspeedTolerance = 10,
            autoStarOnEvent = false,
            fallbackToSavedHosts = true,
        )
        val hosts = listOf(
            SavedCommaHost(name = "Tailscale C4", host = "100.74.12.8", port = 5002),
            SavedCommaHost(name = "Hotspot", host = "192.168.43.1", port = 5001),
        )
        val home = SavedPlace("Home", "123 Main St", 37.4419, -122.1430, tag = "home")
        val work = SavedPlace("Work", "456 Alma St", 37.4450, -122.1600, tag = "work")
        val places = listOf(SavedPlace("Supercharger", "789 Bayshore", 37.4600, -122.1200))

        val json = SettingsBackupCodec.exportJson(originalSettings, hosts, home, work, places)
        val restored = SettingsBackupCodec.importJson(json)
        assertNotNull(restored)
        restored!!

        assertEquals(originalSettings.manualHost, restored.settings.manualHost)
        assertEquals(originalSettings.port, restored.settings.port)
        assertEquals(originalSettings.isMetric, restored.settings.isMetric)
        assertEquals(originalSettings.activePreset, restored.settings.activePreset)
        assertEquals(originalSettings.overspeedTolerance, restored.settings.overspeedTolerance)
        assertEquals(originalSettings.audioSafetyChimes, restored.settings.audioSafetyChimes)
        assertEquals(originalSettings.autoStarOnEvent, restored.settings.autoStarOnEvent)
        assertEquals(originalSettings.fallbackToSavedHosts, restored.settings.fallbackToSavedHosts)
        assertFalse(restored.settings.hudSections.showTorqueBar)
        assertTrue(restored.settings.hudSections.showGForceMeter)
        assertFalse(restored.settings.hudSections.showCompass)
        assertTrue(restored.settings.hudSections.showTripStrip)
        assertEquals(2, restored.hosts.size)
        assertEquals("Tailscale C4", restored.hosts[0].name)
        assertEquals("Home", restored.home?.name)
        assertEquals("Work", restored.work?.name)
        assertEquals(1, restored.savedPlaces.size)
    }

    @Test
    fun rejectsEmptyOrMalformedBackupJson() {
        assertNull(SettingsBackupCodec.importJson(""))
        assertNull(SettingsBackupCodec.importJson("{not valid json"))
        assertNull(SettingsBackupCodec.importJson("{\"schemaVersion\":1}"))
    }

    @Test
    fun keepsConnectivitySettingsAndNeverExportsPassphrases() {
        val original = CommaSettings(
            connectivityMode = ConnectivityMode.WIFI_DIRECT_AP,
            telemetryOnly = true,
            wifiDirectSsid = "DIRECT-car",
            wifiDirectPassphrase = "secret-direct",
            commaApSsid = "comma-ap",
            commaApPassphrase = "secret-ap",
            videoScaleMode = VideoScaleMode.AUTOMATIC,
            hudSize = HudSize.LARGE,
            driverSide = DriverSide.RIGHT,
        )
        val json = SettingsBackupCodec.exportJson(original, emptyList(), null, null, emptyList())
        assertFalse(json.contains("secret-direct"))
        assertFalse(json.contains("secret-ap"))

        val restored = SettingsBackupCodec.importJson(json, current = original)!!.settings
        assertEquals(original, restored)

        // Neither switches what is stored about the car's location, nor the demo
        val other = SettingsBackupCodec.exportJson(original.copy(vehicleLocationEnabled = true, demoMode = true), emptyList(), null, null, emptyList())
        assertEquals(original, SettingsBackupCodec.importJson(other, current = original)!!.settings)
        val withLocation = original.copy(vehicleLocationEnabled = true)
        assertEquals(withLocation, SettingsBackupCodec.importJson(json, current = withLocation)!!.settings)

        // A backup written before these fields existed must not reset them.
        val old = SettingsBackupCodec.importJson("""{"schemaVersion":1,"settings":{}}""", current = original)!!.settings
        assertEquals(ConnectivityMode.WIFI_DIRECT_AP, old.connectivityMode)
        assertTrue(old.telemetryOnly)
        assertEquals(HudSize.LARGE, old.hudSize)
        assertEquals(DriverSide.RIGHT, old.driverSide)
        assertEquals("secret-ap", old.commaApPassphrase)
    }

    @Test
    fun bluetoothIsKeptAndLeavesTheVideoChoiceAlone() {
        val original = CommaSettings(connectivityMode = ConnectivityMode.BLUETOOTH)
        assertTrue(original.statsOnly)
        val json = SettingsBackupCodec.exportJson(original, emptyList(), null, null, emptyList())
        val restored = SettingsBackupCodec.importJson(json)!!.settings
        assertEquals(ConnectivityMode.BLUETOOTH, restored.connectivityMode)
        assertFalse(restored.telemetryOnly)
        // What an older app does with a way it does not know
        val unknown = json.replace("BLUETOOTH", "SOMETHING_NEWER")
        assertEquals(ConnectivityMode.AUTO_LAN, SettingsBackupCodec.importJson(unknown)!!.settings.connectivityMode)
    }

    @Test
    fun passwordsStayOutOfTheDiagnosticsReport() {
        val settings = CommaSettings(wifiDirectPassphrase = "secret-direct", commaApPassphrase = "secret-ap", accessKey = "SECRETKEY")
        val report = DiagnosticsBundleBuilder.buildReport(
            ai.comma.auto.model.OpenpilotUiState().snapshot(), settings, DriveInsightsSummary(), watchdogStale = false, watchdogRestarts = 0,
        )
        for (secret in listOf("secret-direct", "secret-ap", "SECRETKEY")) assertFalse(report.contains(secret))
    }
}
