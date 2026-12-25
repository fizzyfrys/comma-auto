package ai.comma.auto.protocol

import ai.comma.auto.model.EngagementStatus
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiState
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
class CerealJsonAdapterTest {

    @Test
    fun parsesConcatenatedPayloadsAndSanitizesNaN() {
        var disconnectReason: String? = null
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter(onDisconnectMessage = { reason -> disconnectReason = reason })

        val msg1 = """{"type":"carState","data":{"vEgo":26.82,"vEgoCluster":27.0,"vCruiseCluster":112.654}}"""
        val msg2 = """{"type":"selfdriveState","data":{"enabled":true,"experimentalMode":false,"alertText1":"Check Road","alertText2":"Sensor Notice","alertSize":"mid","alertStatus":"userPrompt","state":"enabled"}}"""
        val msg3 = """{"type":"modelV2","data":{"position":{"x":[0.0,10.0,NaN,30.0],"y":[0.0,0.1,0.2,0.3],"z":[0.0,0.0,0.0,0.0]},"laneLines":[{"x":[0.0,30.0],"y":[-1.8,-1.8],"z":[0.0,0.0]}],"laneLineProbs":[0.9,0.95,0.92,0.4],"roadEdges":[{"x":[0.0,30.0],"y":[-4.0,-4.0],"z":[0.0,0.0]}],"roadEdgeStds":[0.2,0.3],"acceleration":{"x":[0.2,0.3]}}}"""

        val updated = adapter.apply(state, msg1 + msg2 + msg3)
        assertTrue(updated)

        val snap = state.snapshot()
        assertEquals(EngagementStatus.ENGAGED, snap.status)
        assertEquals("Check Road", snap.alertText1)
        assertEquals(OpenpilotUiState.ALERT_SIZE_MID, snap.alertSize)
        assertEquals(OpenpilotUiState.ALERT_STATUS_USER_PROMPT, snap.alertStatus)
        assertEquals(4, snap.pathX.size)
        assertEquals(0.0, snap.pathX[2], 1e-6)
        assertEquals(30.0, snap.pathX[3], 1e-6)
        assertEquals(70.0, snap.setSpeed, 0.2)

        adapter.apply(state, """{"type":"disconnect","data":"Another client connected"}""")
        assertEquals("Another client connected", disconnectReason)
    }

    @Test
    fun handlesFragmentedMessagesAndRiViewTargetSpeed() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()

        adapter.apply(state, """{"type":"carState","data":{"vEgo":20.0,"vEgoCluster":20.0,"vCruiseCluster":112.654}}""")
        adapter.apply(state, """{"type":"carControl","data":{"longActive":true}}""")
        adapter.apply(state, """{"type":"longitudinalPlanSP","data":{"vTarget":22.352,"longitudinalPlanSource":"turn"}}""")
        adapter.apply(state, """{"type":"radarState","data":{"leadOne":{"status":true,"dRel":32.5,"vRel":-1.2,"yRel":0.1}}}""")

        // Send partial fragment first
        assertFalse(adapter.apply(state, """{"type":"deviceState","data":{"deviceType":"tizi","""))
        assertFalse(adapter.apply(state, """"maxTempC":58.4}}"""))

        val snap = state.snapshot()
        assertTrue(snap.hasActiveReducedTarget)
        assertEquals(50.0, snap.setSpeed, 0.3)
        assertNotNull(snap.leadOne)
        assertEquals(32.5, snap.leadOne!!.dRel, 1e-6)
        assertEquals("tizi", snap.deviceType)
        assertEquals(58.4, snap.maxTempC, 1e-6)
    }

    @Test
    fun parsesOpenpilotV1AutospeedPresentLeadAndDriverMonitoring() {
        val state = OpenpilotUiState()
        state.setPreferences(isMetric = true)
        val adapter = CerealJsonAdapter()

        adapter.apply(
            state,
            """{"type":"deviceState","data":{"deviceType":"mici","maxTempC":54.2,"thermalStatus":"green","networkType":"wifi","memoryUsagePercent":47}}""",
        )
        adapter.apply(
            state,
            """{"type":"liveCalibration","data":{"calStatus":"calibrated","calPerc":100}}""",
        )
        adapter.apply(
            state,
            """{"type":"radarState","data":{"leadOne":{"present":true,"dRel":28.5,"vRel":-1.8,"yRel":0.0}}}""",
        )
        adapter.apply(
            state,
            """{"type":"carState","data":{"vEgo":25.0,"vEgoCluster":25.0,"vCruiseCluster":112.0,"leftBlinker":true,"rightBlindspot":true,"aEgo":-1.2,"standstill":false,"gasPressed":false,"brakePressed":false}}""",
        )
        adapter.apply(
            state,
            """{"type":"carControl","data":{"latActive":true,"longActive":true,"actuators":{"accel":-1.35}}}""",
        )
        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":true,"experimentalMode":false,"personality":"standard","state":"enabled","alertSize":"none","alertStatus":"normal","alertText1":"","alertText2":""}}""",
        )
        adapter.apply(
            state,
            """{"type":"longitudinalPlan","data":{"allowThrottle":true,"shouldStop":false,"aTarget":-1.1,"fcw":false,"longitudinalPlanSource":"e2e","personality":"relaxed","speeds":[25.0,21.0,15.0]}}""",
        )
        adapter.apply(
            state,
            """{"type":"driverMonitoringState","data":{"faceDetected":true,"isDistracted":false,"awarenessStatus":0.85,"isActiveMode":true,"sleepDetected":true}}""",
        )

        val snap = state.snapshot()
        assertEquals("comma 4", snap.friendlyDeviceName)
        assertEquals(100, snap.calPerc)
        assertEquals("wifi", snap.networkType)
        assertEquals(47, snap.memoryUsagePercent)
        assertNotNull(snap.leadOne)
        assertEquals(28.5, snap.leadOne!!.dRel, 1e-6)
        assertTrue(snap.leftBlinker)
        assertFalse(snap.rightBlinker)
        assertTrue(snap.rightBlindspot)
        assertFalse(snap.leftBlindspot)
        assertEquals(-1.2, snap.aEgo, 1e-6)
        assertTrue(snap.hasOpenpilotLong)
        assertTrue(snap.autospeedActive)
        assertFalse(snap.hasActiveReducedTarget)
        assertEquals(112.0, snap.setSpeed, 0.5)
        assertEquals(54, snap.autospeedTargetDisplay)
        // With the car's own cruise control, openpilot's plan does not slow the car down.
        assertNull(snap.copy(enabled = true, latActive = true, longActive = false).autospeedTargetDisplay)
        assertEquals(-1.2, snap.effectiveAccelMs2, 1e-6)
        assertEquals(-1.35, snap.actuatorsAccel, 1e-6)
        assertEquals(ai.comma.auto.model.DrivingPersonality.RELAXED, snap.personality)
        assertTrue(snap.dmSeen)
        assertTrue(snap.dmFaceDetected)
        assertTrue(snap.dmSleepWarning)
        assertEquals("Sleep Detected", snap.effectiveAlertText1)
        assertEquals(OpenpilotUiState.ALERT_SIZE_MID, snap.effectiveAlertSize)
    }

    @Test
    fun parsesMadsLatOnlyModelMetaCalibrationAndPedalOverrides() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()

        adapter.apply(
            state,
            """{"type":"liveCalibration","data":{"calStatus":"calibrating","calPerc":42}}""",
        )
        adapter.apply(
            state,
            """{"type":"carState","data":{"vEgo":0.0,"vEgoCluster":0.0,"vCruiseCluster":96.5,"standstill":true,"gasPressed":true,"brakePressed":true}}""",
        )
        adapter.apply(
            state,
            """{"type":"carControl","data":{"latActive":true,"longActive":false,"actuators":{"accel":0.0}}}""",
        )
        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":false,"experimentalMode":false,"state":"disabled"}}""",
        )
        adapter.apply(
            state,
            """{"type":"selfdriveStateSP","data":{"mads":{"enabled":true,"active":true}}}""",
        )
        adapter.apply(
            state,
            """{"type":"modelV2","data":{"meta":{"laneChangeState":1,"laneChangeDirection":2}}}""",
        )

        val snap = state.snapshot()
        assertTrue(snap.isCalibrating)
        assertEquals(42, snap.calPerc)
        assertTrue(snap.standstill)
        assertFalse(snap.isStopped)
        assertTrue(snap.gasPressed)
        assertTrue(snap.brakePressed)
        assertTrue(snap.isMadsLatOnly)
        assertFalse(snap.isStockAccLong)
        assertFalse(snap.hasOpenpilotLong)
        assertTrue(snap.isLaneChanging)
        assertEquals(2, snap.laneChangeDirection)

        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":true,"experimentalMode":false,"state":"enabled"}}""",
        )
        val snap2 = state.snapshot()
        assertTrue(snap2.isStockAccLong)
        assertFalse(snap2.isMadsLatOnly)
        assertFalse(snap2.hasOpenpilotLong)
        assertTrue(snap2.isStopped)
    }

    @Test
    fun parsesLongOnlyOnroadEventsTorqueLaneGuardAndConfidence() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()

        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":false,"experimentalMode":false,"state":"disabled"}}""",
        )
        adapter.apply(
            state,
            """{"type":"carState","data":{"vEgo":20.0,"vEgoCluster":20.0,"vCruiseCluster":100.0,"steeringRateDeg":4.5,"steeringTorque":-1.2,"gearShifter":"drive"}}""",
        )
        adapter.apply(
            state,
            """{"type":"carControl","data":{"longActive":true,"latActive":false,"actuators":{"accel":0.4,"steeringAngleDeg":3.5}}}""",
        )
        assertEquals(ai.comma.auto.model.EngagementStatus.LONG_ONLY, state.snapshot().status)
        assertTrue(state.snapshot().isLongOnly)

        adapter.apply(state, """{"type":"onroadEvents","data":[{"overrideLongitudinal":true}]}""")
        assertEquals(ai.comma.auto.model.EngagementStatus.OVERRIDE, state.snapshot().status)
        assertTrue(state.snapshot().overrideLongitudinal)

        adapter.apply(state, """{"type":"onroadEvents","data":[{"overrideLongitudinal":false}]}""")
        adapter.apply(state, """{"type":"controlsState","data":{"curvature":0.002,"desiredCurvature":0.003,"lateralControlState":{"angleState":{"saturated":false}}}}""")
        adapter.apply(state, """{"type":"carControl","data":{"longActive":true,"latActive":true,"actuators":{"accel":0.5,"steeringAngleDeg":5.0}}}""")
        adapter.apply(
            state,
            """{"type":"carControlSP","data":{"laneGuard":{"enabled":true,"active":true,"curvature":0.0005,"source":"model","leftLineGuarded":true}}}""",
        )
        adapter.apply(state, """{"type":"vehicleParameters","data":{"roll":0.02}}""")
        adapter.apply(state, """{"type":"carParams","data":{"brand":"RIVIAN","flags":2,"maxLateralAccel":2.8}}""")
        adapter.apply(state, """{"type":"carOutput","data":{"actuatorsOutput":{"torque":-0.35,"torqueOutputCan":-0.35}}}""")
        adapter.apply(
            state,
            """{"type":"modelV2","data":{"position":{"x":[0.0,10.0],"y":[0.0,0.2],"z":[0.0,0.0]},"meta":{"disengagePredictions":{"brakeDisengageProbs":[0.5],"steerOverrideProbs":[0.2]}}}}""",
        )

        val snap = state.snapshot()
        assertTrue(snap.showsLaneGuard)
        assertEquals(0.5, snap.laneGuardPush, 1e-6)
        assertEquals("RIVIAN", snap.carBrand)
        assertEquals(2, snap.carFlags)
        assertEquals(ai.comma.auto.model.LateralSteeringMode.TORQUE, snap.effectiveSteeringMode)
        assertTrue(snap.torqueBarValue > 0.1)
        assertTrue(snap.confidenceSeen)
        assertTrue(snap.modelConfidence < 1.0)
        assertEquals("drive", snap.gearShifter)

        repeat(5) {
            adapter.apply(state, """{"type":"carOutput","data":{"actuatorsOutput":{"torque":0.0,"torqueOutputCan":0.0}}}""")
        }
        assertEquals(ai.comma.auto.model.LateralSteeringMode.ANGLE, state.snapshot().effectiveSteeringMode)
    }

    @Test
    fun parsesNavInstructionVisionPolicyDmSpeedLimitsAndDeviceAliases() {
        val state = OpenpilotUiState()
        var navCallbackCount = 0
        val adapter = CerealJsonAdapter(onNavInstructionUpdate = { navCallbackCount++ })

        adapter.apply(
            state,
            """{"type":"extrinsicsCalibration","data":{"calStatus":1,"rpyCalib":[0.0,0.01,0.0],"height":[1.25]}}""",
        )
        adapter.apply(state, """{"type":"narrowRoadCameraState","data":{"sensor":"os04c10"}}""")
        adapter.apply(
            state,
            """{"type":"deviceState","data":{"deviceType":"tizi","maxTempC":58.0,"cpuTempC":[42.0,67.5,51.0],"freeSpacePercent":62.5,"networkStrength":"good","powerDrawW":5.4}}""",
        )
        adapter.apply(
            state,
            """{"type":"carState","data":{"vEgo":25.0,"vEgoCluster":25.0,"vCruiseCluster":90.0}}""",
        )
        adapter.apply(
            state,
            """{"type":"longitudinalPlanSP","data":{"speedLimit":{"resolver":{"speedLimit":20.0,"speedLimitLast":20.0,"speedLimitFinalLast":20.0,"speedLimitValid":true,"source":"mapd"},"assist":{"state":"active"}}}}""",
        )
        adapter.apply(
            state,
            """{"type":"liveMapDataSP","data":{"roadName":"I-280 North","speedLimitAheadValid":true,"speedLimitAhead":17.88,"speedLimitAheadDistance":180.0}}""",
        )
        adapter.apply(
            state,
            """{"type":"driverMonitoringState","data":{"activePolicy":"vision","visionPolicyState":{"faceDetected":true,"awarenessPercent":84.0,"pose":{"pitch":0.05,"yaw":0.25}}}}""",
        )
        adapter.apply(
            state,
            """{"type":"navInstruction","valid":true,"data":{"maneuverPrimaryText":"US-101 South","maneuverSecondaryText":"San Jose","maneuverType":"off ramp","maneuverModifier":"right","maneuverDistance":240.0,"distanceRemaining":8200.0,"timeRemaining":410.0,"lanes":[{"active":true,"directions":["right"]}]}}""",
        )

        val snap = state.snapshot()
        assertEquals("calibrated", snap.calStatus)
        assertEquals("os04c10", snap.sensor)
        assertEquals(67.5, snap.cpuTempC, 1e-6)
        assertEquals(62.5, snap.freeSpacePercent, 1e-6)
        assertEquals(3, snap.networkStrengthBars)
        assertEquals(5.4, snap.powerDrawW, 1e-6)
        assertEquals("I-280 North", snap.roadName)
        assertTrue(snap.speedLimitValid)
        assertTrue(snap.isOverspeed)
        assertTrue(snap.speedLimitAheadValid)
        assertEquals(180.0, snap.speedLimitAheadDistanceM, 1e-6)
        assertEquals("vision", snap.dmPolicy)
        assertTrue(snap.dmRotationDeg != 90.0)
        assertEquals(1, navCallbackCount)
        assertTrue(snap.navValid)
        assertEquals("US-101 South", snap.navPrimary)
        assertEquals(1, snap.navLanes.size)
        assertTrue(snap.navLanes[0].active)
    }

    @Test
    fun sanitizesNonFiniteTokensOutsideStringsAndPreservesInsideStrings() {
        val adapter = CerealJsonAdapter()
        val state = OpenpilotUiState()
        val msg = """{"type":"deviceState","data":{"deviceType":"tizi","maxTempC":Infinity,"cpuTempC":[-Infinity,+Infinity,NaN,55.0],"networkType":"Infinity NaN -Infinity","freeSpacePercent":60.0}}"""
        val sanitized = CerealJsonAdapter.sanitizeNonFiniteNumbers(msg)
        assertTrue(sanitized.contains(""""networkType":"Infinity NaN -Infinity""""))
        assertTrue(sanitized.contains(""""maxTempC":null"""))
        assertTrue(sanitized.contains("""[null,null,null,55.0]"""))
        adapter.apply(state, msg)
        val snap = state.snapshot()
        assertEquals("tizi", snap.deviceType)
        assertEquals(55.0, snap.maxTempC, 1e-6)
        assertEquals(55.0, snap.cpuTempC, 1e-6)
        assertEquals(60.0, snap.freeSpacePercent, 1e-6)
    }

    @Test
    fun handlesFragmentedNestedObjectsNewlinesAndBracePairsInsideStrings() {
        val adapter = CerealJsonAdapter()
        val state = OpenpilotUiState()

        // Fragment ending with a nested "}" should stay buffered until outer "}" arrives
        val part1 = """{"type":"carState","data":{"vEgo":20.0,"vEgoCluster":20.0,"vCruiseCluster":80.0,"events":[{"""
        val part2 = """}]}}"""
        org.junit.Assert.assertFalse(adapter.apply(state, part1))
        assertEquals(0.0, state.snapshot().vEgo, 1e-6)
        adapter.apply(state, part2)
        assertEquals(20.0, state.snapshot().vEgo, 1e-6)

        // Newline-separated back-to-back objects and "}{" inside a JSON string
        val multi = """{"type":"liveMapDataSP","data":{"roadName":"A}{B"}}""" + "\n" +
            """{"type":"deviceState","data":{"deviceType":"mici","maxTempC":48.0}}"""
        adapter.apply(state, multi)
        assertEquals("A}{B", state.snapshot().roadName)
        assertEquals("mici", state.snapshot().deviceType)
        assertEquals(48.0, state.snapshot().maxTempC, 1e-6)
    }

    @Test
    fun passesMicrophoneSoundOn() {
        val heard = mutableListOf<Pair<List<Byte>, Int>>()
        val adapter = CerealJsonAdapter(onMicrophone = { pcm, rate -> heard += pcm.toList() to rate })
        adapter.apply(OpenpilotUiState(), """{"type":"rawAudioData","data":{"pcm16":"AQACAA==","sampleRate":16000}}""")
        assertEquals(listOf(listOf<Byte>(1, 0, 2, 0) to 16_000), heard)
    }

    @Test
    fun readsCurrentOpenpilotFieldNames() {
        val state = ai.comma.auto.model.OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        adapter.apply(
            state,
            """{"type":"driverMonitoringState","data":{"activePolicy":"vision","visionPolicyState":{"awarenessPercent":95,"isDistracted":true,"faceDetected":true,"alwaysOnSleep":{"warning":true}}}}""",
        )
        assertTrue(state.snapshot().dmSleepWarning)

        assertEquals("green", adapter.parseThermalStatus("ok"))
        assertEquals("red", adapter.parseThermalStatus("overheated"))
        assertEquals("danger", adapter.parseThermalStatus("critical"))

        adapter.apply(state, """{"type":"gpsLocation","data":{"hasFix":true,"latitude":37.0,"longitude":-122.0}}""")
        adapter.apply(state, """{"type":"gpsLocationExternal","data":{"hasFix":false,"latitude":0.0,"longitude":0.0}}""")
        assertTrue(state.snapshot().gpsFix)
        assertEquals(37.0, state.snapshot().gpsLat, 1e-9)
    }

    private fun CerealJsonAdapter.send(state: OpenpilotUiState, type: String, data: String) =
        apply(state, """{"type":"$type","data":$data}""")

    @Test
    fun gasWhileDrivingByHandIsNotEngaged() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        adapter.send(state, "selfdriveState", """{"enabled":false,"state":"disabled"}""")
        adapter.send(state, "carControl", """{"latActive":false,"longActive":false}""")
        adapter.send(state, "onroadEvents", """[{"name":"gasPressedOverride","overrideLongitudinal":true}]""")
        assertEquals(EngagementStatus.DISENGAGED, state.snapshot().status)

        adapter.send(state, "selfdriveState", """{"enabled":true,"state":"overriding"}""")
        assertEquals(EngagementStatus.OVERRIDE, state.snapshot().status)
    }

    @Test
    fun crashWarningOfThePlannerCountsOnlyWhileEngaged() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        adapter.send(state, "longitudinalPlan", """{"fcw":true}""")
        adapter.send(state, "selfdriveState", """{"enabled":false,"state":"disabled"}""")
        assertFalse(state.snapshot().fcw)
        assertEquals("", state.snapshot().effectiveAlertText1)

        adapter.send(state, "selfdriveState", """{"enabled":true,"state":"enabled"}""")
        assertEquals("BRAKE!", state.snapshot().effectiveAlertText1)
    }

    @Test
    fun oneSleepyCameraFrameIsNoSleepWarning() {
        val state = OpenpilotUiState()
        CerealJsonAdapter().send(
            state, "driverMonitoringState",
            """{"activePolicy":"vision","visionPolicyState":{"alwaysOnSleep":{"warning":false},"distractedTypes":{"sleep":true}}}""",
        )
        assertFalse(state.snapshot().dmSleepWarning)
        assertEquals("", state.snapshot().effectiveAlertText1)
    }

    @Test
    fun missingThrottleInformationIsNotNoThrottle() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        adapter.send(state, "longitudinalPlan", """{"allowThrottle":false}""")
        assertTrue(state.snapshot().allowThrottle)
        adapter.send(state, "longitudinalPlan", """{"allowThrottle":true}""")
        adapter.send(state, "longitudinalPlan", """{"allowThrottle":false}""")
        assertFalse(state.snapshot().allowThrottle)
        adapter.reset()
        adapter.send(state, "longitudinalPlan", """{"allowThrottle":false}""")
        assertTrue(state.snapshot().allowThrottle)
    }

    @Test
    fun speedTargetIsShownOnlyWhenThePlanSlowsDown() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        for ((speeds, target) in listOf("[18.0,19.0,21.0]" to null, "[25.0,24.9,24.8]" to null, "[25.0,22.0,20.0]" to 72.0)) {
            adapter.send(state, "longitudinalPlan", """{"speeds":$speeds}""")
            assertEquals(speeds, target, state.snapshot().plannedSpeedKph)
        }
    }

    @Test
    fun theCommaTellsWhetherExperimentalModeHasASwitch() {
        fun snapshot(selfdriveState: String, generation: OpenpilotGeneration) = OpenpilotUiState().also { state ->
            state.setPreferences(generation = generation)
            val adapter = CerealJsonAdapter()
            adapter.send(state, "carControl", """{"latActive":true,"longActive":true}""")
            adapter.send(state, "longitudinalPlan", """{"shouldStop":true}""")
            adapter.send(state, "selfdriveState", """{"enabled":true,"state":"enabled",$selfdriveState}""")
        }.snapshot()

        for (setting in OpenpilotGeneration.entries) {
            val normal = snapshot(""""experimentalMode":false,"deprecated":{}""", setting)
            assertFalse(normal.autospeedActive)
            assertTrue(normal.isStopping) // behind a stopped car
            assertTrue(snapshot(""""experimentalMode":true""", setting).legacyExperimental)
            assertTrue(snapshot(""""deprecated":{"experimentalMode":false}""", setting).autospeedActive)
            // Over Bluetooth the field may be missing, and then the setting decides.
            assertEquals(setting == OpenpilotGeneration.V1_AUTOSPEED, snapshot(""""alertText1":""""", setting).autospeedActive)
        }
    }

    @Test
    fun saysWhyOpenpilotCannotBeEngaged() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        fun reason(events: String, cruiseState: String): String? {
            adapter.send(state, "onroadEvents", events)
            adapter.send(state, "carState", """{"cruiseState":$cruiseState}""")
            return state.snapshot().notReadyReason
        }
        val on = """{"available":true}"""
        val off = """{"available":false}"""
        val lowMemory = """{"name":"lowMemory","noEntry":true}"""
        assertNull(reason("[]", on))
        assertNull(reason("[]", """{"enabled":false}"""))
        assertNull(reason("""[{"name":"wrongGear","noEntry":true},{"name":"doorOpen"}]""", on))
        assertEquals("SEATBELT", reason("""[$lowMemory,{"name":"seatbeltNotLatched","noEntry":true}]""", off))
        assertEquals("NOT READY", reason("[$lowMemory]", on))
        assertEquals("CRUISE OFF", reason("[$lowMemory]", off))
        assertEquals("CRUISE OFF", reason("[]", off))
        state.resetTelemetry()
        assertNull(state.snapshot().notReadyReason)
    }

    @Test
    fun carSignDoesNotReplaceWhatSunnypilotDecided() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        adapter.send(state, "carStateSP", """{"speedLimit":20.0}""")
        assertEquals(20.0, state.snapshot().activeSpeedLimitMs!!, 1e-6)

        val plan = """{"speedLimit":{"resolver":{"speedLimit":0.0,"speedLimitLast":11.0,"speedLimitLastValid":true,"speedLimitFinalLast":11.0,"source":"none"}}}"""
        adapter.send(state, "longitudinalPlanSP", plan)
        adapter.send(state, "carStateSP", """{"speedLimit":20.0}""")
        assertEquals(11.0, state.snapshot().activeSpeedLimitMs!!, 1e-6)
        assertFalse(state.snapshot().speedLimitValid)
    }

    @Test
    fun pausedMadsReachesTheHud() {
        val state = OpenpilotUiState()
        CerealJsonAdapter().send(state, "selfdriveStateSP", """{"mads":{"state":"paused","enabled":true,"active":false,"available":true}}""")
        assertTrue(state.snapshot().isMadsPaused)
        assertTrue(state.snapshot().madsAvailable)
    }
}
