package ai.comma.auto.service

import ai.comma.auto.model.ConnectionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Uses demo mode so nothing touches the network or native WebRTC. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundWorkLifecycleTest {

    private fun demoOrchestrator() = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication()).apply {
        updateSettings { it.copy(demoMode = true) }
    }

    @Test
    fun browserViewSurvivesClosingTheLastScreenAndTearsDownWhenStopped() {
        val orchestrator = demoOrchestrator()
        orchestrator.acquireClient()
        try {
            assertNotNull(orchestrator.toggleBrowserView())
            orchestrator.releaseClient()
            assertTrue(orchestrator.isBrowserViewRunning())
            assertEquals(ConnectionPhase.DEMO_SIMULATION, orchestrator.uiState.snapshot().phase)

            // Reopening and leaving again must not leak or drop the session.
            orchestrator.acquireClient()
            orchestrator.releaseClient()
            assertTrue(orchestrator.isBrowserViewRunning())
        } finally {
            orchestrator.stopBrowserView()
        }
        assertFalse(orchestrator.isBrowserViewRunning())
        assertEquals(ConnectionPhase.DISCONNECTED, orchestrator.uiState.snapshot().phase)
    }

    @Test
    fun driverCameraIsNotKeptAfterLeaving() {
        val orchestrator = demoOrchestrator()
        orchestrator.acquireClient()
        orchestrator.updateSettings { it.copy(cameraMode = ai.comma.auto.model.CameraMode.DRIVER) }
        orchestrator.releaseClient()
        assertEquals(ai.comma.auto.model.CameraMode.AUTO, orchestrator.currentSettings().cameraMode)
        assertEquals(ai.comma.auto.model.CameraStreamType.ROAD, orchestrator.uiState.snapshot().streamType)
    }

    @Test
    fun driverCameraStaysLabelledWhileOtherSettingsChange() {
        val orchestrator = demoOrchestrator()
        orchestrator.acquireClient()
        orchestrator.updateSettings { it.copy(cameraMode = ai.comma.auto.model.CameraMode.DRIVER) }
        orchestrator.updateSettings { it.copy(lastKnownHost = "192.168.1.2") } // happens after every connection
        orchestrator.cycleHudLayout()
        assertEquals(ai.comma.auto.model.CameraMode.DRIVER, orchestrator.currentSettings().cameraMode)
        assertEquals(ai.comma.auto.model.CameraStreamType.DRIVER, orchestrator.uiState.snapshot().streamType)

        // Android ends the app without warning: the next run starts on Auto, and stays there.
        val next = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication())
        assertEquals(ai.comma.auto.model.CameraMode.AUTO, next.currentSettings().cameraMode)
        next.updateSettings { it.copy(isMetric = true) }
        assertEquals(ai.comma.auto.model.CameraMode.AUTO, next.currentSettings().cameraMode)
        orchestrator.releaseClient()
    }

    @Test
    fun closingTheLastScreenWithNothingRunningDisconnects() {
        val orchestrator = demoOrchestrator()
        orchestrator.acquireClient()
        orchestrator.releaseClient()
        assertEquals(ConnectionPhase.DISCONNECTED, orchestrator.uiState.snapshot().phase)
    }

    @Test
    fun videoIsOnlyConvertedWhileSomethingUsesIt() {
        val orchestrator = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication())
        val screen = {}
        assertFalse(orchestrator.isVideoWanted())
        orchestrator.uiState.addFrameListener(screen)
        assertTrue(orchestrator.isVideoWanted())
        orchestrator.uiState.removeFrameListener(screen)
        assertFalse(orchestrator.isVideoWanted())
        orchestrator.updateSettings { it.copy(dashcamLoopBuffer = true) }
        assertTrue(orchestrator.isVideoWanted())
    }

    @Test
    fun aHotPhoneRestsTheVideoWithoutTouchingTheUsersChoice() {
        val orchestrator = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication())
        fun snap() = orchestrator.uiState.snapshot()
        assertTrue(orchestrator.setResting(VideoRest.State.UNSEEN))
        assertTrue(snap().statsOnly && !snap().phoneHot)
        assertFalse("the video is off already", orchestrator.setResting(VideoRest.State.HOT))
        assertTrue(snap().statsOnly && snap().phoneHot)
        assertFalse(orchestrator.currentSettings().statsOnly)
        assertFalse(CommaSettingsRepository(RuntimeEnvironment.getApplication()).load().statsOnly)

        orchestrator.setStatsOnly(true)
        assertFalse("then the user is the reason", snap().phoneHot)
        assertFalse("and nothing has to start again", orchestrator.setResting(VideoRest.State.NONE))
        orchestrator.setStatsOnly(false)
        orchestrator.setResting(VideoRest.State.HOT)
        orchestrator.showVideoAnyway()
        assertFalse(snap().statsOnly || snap().phoneHot)
    }

    @Test
    fun aCommaThatStaysAwayIsSearchedForLessOften() {
        assertTrue(CommaConnectionOrchestrator.isSweepDue(emptySearches = 4, sinceSweepMs = 10_000L))
        assertFalse(CommaConnectionOrchestrator.isSweepDue(emptySearches = 5, sinceSweepMs = 10_000L))
        assertTrue(CommaConnectionOrchestrator.isSweepDue(emptySearches = 500, sinceSweepMs = 60_000L))
    }

    @Test
    fun theDemoNeverCountsAsADrive() {
        val orchestrator = demoOrchestrator()
        orchestrator.acquireClient()
        try {
            val deadline = System.currentTimeMillis() + 5_000
            while (orchestrator.uiState.snapshot().vEgo < 1.0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertTrue(orchestrator.uiState.snapshot().vEgo >= 1.0)
            Thread.sleep(1_000) // longer than two samples of a real drive
            assertFalse(orchestrator.driveInsights.currentTripMetrics().active)
        } finally {
            orchestrator.releaseClient()
        }
        assertTrue(orchestrator.driveInsights.listRecentTrips().isEmpty())
        assertTrue(orchestrator.eventRepo.listEvents().isEmpty())
    }

    @Test
    fun aMarkAlsoSavesTheLastSecondsUnlessTheyAreSavedAlready() {
        val orchestrator = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication())
        fun fill() = repeat(3) { orchestrator.rollingClipBuffer.pushFrame(ByteArray(10), 320, 180) }
        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        fill()
        assertFalse("off", orchestrator.bookmarkMoment())
        orchestrator.updateSettings { it.copy(dashcamLoopBuffer = true) }
        orchestrator.rollingClipBuffer.clear()
        assertFalse("nothing to save yet", orchestrator.bookmarkMoment())
        fill()
        assertTrue(orchestrator.bookmarkMoment())
        assertFalse("just saved", orchestrator.bookmarkMoment())
        assertEquals(4, orchestrator.eventRepo.listEvents().size)

        val offline = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication())
        repeat(3) { offline.rollingClipBuffer.pushFrame(ByteArray(10), 320, 180) }
        assertFalse("the picture may be old", offline.bookmarkMoment())
    }

    @Test
    fun restoringBackupWithLocationOffKeepsRoutes() {
        val orchestrator = demoOrchestrator()
        val backup = orchestrator.exportSettingsBackup() // location is off by default
        orchestrator.updateSettings { it.copy(vehicleLocationEnabled = true) }
        orchestrator.tripRouteStore.recordPoint(37.0, -122.0, 20.0, engaged = true, madsOnly = false, nowMs = 1_000L)
        orchestrator.tripRouteStore.recordPoint(37.1, -122.0, 20.0, engaged = true, madsOnly = false, nowMs = 9_000L)
        orchestrator.tripRouteStore.finalizeTrip("t", "", "")
        assertEquals(1, orchestrator.tripRouteStore.listRoutes().size)

        assertTrue(orchestrator.importSettingsBackup(backup))
        assertEquals(1, orchestrator.tripRouteStore.listRoutes().size)
        assertTrue(orchestrator.currentSettings().vehicleLocationEnabled)
        orchestrator.updateSettings { it.copy(vehicleLocationEnabled = false) }
        assertTrue(orchestrator.tripRouteStore.listRoutes().isEmpty())
    }
}
