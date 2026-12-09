package me.rerere.rikkahub.ui.pages.onboarding.v3

import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingMotionStateMachineTest {

    @Test
    fun `shouldEnterMain requires both connectionReady and at least 3 completed waves`() {
        assertFalse(shouldEnterMain(connectionReady = false, wavesCompleted = 0))
        assertFalse(shouldEnterMain(connectionReady = false, wavesCompleted = 2))
        assertFalse(shouldEnterMain(connectionReady = false, wavesCompleted = 3))
        assertFalse(shouldEnterMain(connectionReady = false, wavesCompleted = 8))

        assertFalse(shouldEnterMain(connectionReady = true, wavesCompleted = 0))
        assertFalse(shouldEnterMain(connectionReady = true, wavesCompleted = 1))
        assertFalse(shouldEnterMain(connectionReady = true, wavesCompleted = 2))

        assertTrue(shouldEnterMain(connectionReady = true, wavesCompleted = 3))
        assertTrue(shouldEnterMain(connectionReady = true, wavesCompleted = 4))
        assertTrue(shouldEnterMain(connectionReady = true, wavesCompleted = 8))
    }

    @Test
    fun `fast connection ready during wave 2 waits until wave 3 completes before converging`() {
        val machine = LoginWaveStateMachine()
        machine.startConnecting()
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)
        assertEquals(1, machine.currentState.waveIndex)
        assertEquals(0, machine.currentState.wavesCompleted)

        // 第 1 波播完，未就绪
        machine.onWaveCompleted()
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)
        assertEquals(1, machine.currentState.wavesCompleted)

        // 第 2 波进行中网络就绪：不得立即切入合拢/主屏
        machine.onWaveStarted()
        assertEquals(2, machine.currentState.waveIndex)
        machine.onStageChanged(HermesOnboardingProgress.SYNCING_MODELS)
        machine.onConnectionReady()
        assertTrue(machine.currentState.connectionReady)
        assertEquals(HermesOnboardingProgress.READY, machine.currentState.stage)
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)

        // 第 2 波播完仍不足 3 波，继续播第 3 波
        machine.onWaveCompleted()
        assertEquals(2, machine.currentState.wavesCompleted)
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)

        // 第 3 波开始与结束：满 3 波且已就绪 → 进入合拢态
        machine.onWaveStarted()
        assertEquals(3, machine.currentState.waveIndex)
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)

        machine.onWaveCompleted()
        assertEquals(3, machine.currentState.wavesCompleted)
        assertEquals(LoginWavePhase.CONVERGING, machine.currentState.phase)

        // 合拢结束 → 退场 → 完成
        machine.onConvergenceFinished()
        assertEquals(LoginWavePhase.EXITING, machine.currentState.phase)
        machine.onExitTransitionFinished()
        assertEquals(LoginWavePhase.COMPLETED, machine.currentState.phase)
    }

    @Test
    fun `slow connection ready during wave 8 finishes wave 8 before converging`() {
        val machine = LoginWaveStateMachine()
        machine.startConnecting()

        // 前 7 波全部播完时网络尚未就绪，持续循环不中断
        for (wave in 1..7) {
            if (wave > 1) {
                machine.onWaveStarted()
            }
            assertEquals(wave, machine.currentState.waveIndex)
            machine.onWaveCompleted()
            assertEquals(wave, machine.currentState.wavesCompleted)
            assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)
        }

        // 第 8 波进行中网络就绪：必须先把第 8 波播完，禁止中途截断
        machine.onWaveStarted()
        assertEquals(8, machine.currentState.waveIndex)
        assertTrue(machine.currentState.waveInProgress)
        machine.onConnectionReady()
        assertTrue(machine.currentState.connectionReady)
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)

        // 第 8 波结束瞬间立刻进入合拢态
        machine.onWaveCompleted()
        assertEquals(8, machine.currentState.wavesCompleted)
        assertFalse(machine.currentState.waveInProgress)
        assertEquals(LoginWavePhase.CONVERGING, machine.currentState.phase)
    }

    @Test
    fun `connection ready simultaneous with wave 3 completion converges immediately without wave 4`() {
        // 情形 A：第 3 波临近结束时就绪，随后第 3 波完成
        val machineA = LoginWaveStateMachine()
        machineA.startConnecting()
        machineA.onWaveCompleted() // wave 1 done
        machineA.onWaveStarted()
        machineA.onWaveCompleted() // wave 2 done
        machineA.onWaveStarted() // wave 3 active
        assertEquals(3, machineA.currentState.waveIndex)

        machineA.onConnectionReady()
        assertEquals(LoginWavePhase.PULSING, machineA.currentState.phase)
        machineA.onWaveCompleted() // wave 3 done
        assertEquals(3, machineA.currentState.wavesCompleted)
        assertEquals(3, machineA.currentState.waveIndex)
        assertEquals(LoginWavePhase.CONVERGING, machineA.currentState.phase)

        // 情形 B：第 3 波刚结束处于波末间隙，同拍到达就绪事件，直接合拢不再启第 4 波
        val machineB = LoginWaveStateMachine()
        machineB.startConnecting()
        machineB.onWaveCompleted() // wave 1 done
        machineB.onWaveStarted()
        machineB.onWaveCompleted() // wave 2 done
        machineB.onWaveStarted()
        machineB.onWaveCompleted() // wave 3 done, waveInProgress = false
        assertEquals(3, machineB.currentState.wavesCompleted)
        assertEquals(LoginWavePhase.PULSING, machineB.currentState.phase)

        machineB.onConnectionReady()
        assertEquals(3, machineB.currentState.waveIndex)
        assertEquals(3, machineB.currentState.wavesCompleted)
        assertEquals(LoginWavePhase.CONVERGING, machineB.currentState.phase)
    }

    @Test
    fun `stage callbacks update label only without advancing waveIndex or entering early`() {
        val machine = LoginWaveStateMachine()
        machine.startConnecting()
        assertEquals(1, machine.currentState.waveIndex)
        assertEquals(0, machine.currentState.wavesCompleted)

        machine.onStageChanged(HermesOnboardingProgress.SYNCING_MODELS)
        machine.onStageChanged(HermesOnboardingProgress.SYNCING_SESSIONS)
        machine.onStageChanged(HermesOnboardingProgress.READY)

        assertEquals(1, machine.currentState.waveIndex)
        assertEquals(0, machine.currentState.wavesCompleted)
        assertEquals(HermesOnboardingProgress.READY, machine.currentState.stage)
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)
        assertFalse(machine.currentState.connectionReady)
    }

    @Test
    fun `connection failure resets wave counters and retry requires 3 fresh waves`() {
        val machine = LoginWaveStateMachine()
        machine.startConnecting()
        machine.onWaveCompleted()
        machine.onWaveStarted()
        machine.onWaveCompleted()
        assertEquals(2, machine.currentState.wavesCompleted)

        val firstSessionId = machine.currentState.sessionId
        machine.onConnectionFailed()
        assertEquals(LoginWavePhase.IDLE, machine.currentState.phase)
        assertEquals(0, machine.currentState.waveIndex)
        assertEquals(0, machine.currentState.wavesCompleted)
        assertFalse(machine.currentState.connectionReady)
        assertNull(machine.currentState.stage)

        // 重试应开启新会话并重新计满 3 波
        machine.startConnecting()
        assertEquals(firstSessionId + 1, machine.currentState.sessionId)
        assertEquals(1, machine.currentState.waveIndex)
        machine.onConnectionReady()
        machine.onWaveCompleted() // 1
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)
        machine.onWaveStarted()
        machine.onWaveCompleted() // 2
        assertEquals(LoginWavePhase.PULSING, machine.currentState.phase)
        machine.onWaveStarted()
        machine.onWaveCompleted() // 3
        assertEquals(LoginWavePhase.CONVERGING, machine.currentState.phase)
    }

    @Test
    fun `collapse duration scales with travel distance within 420 to 520 ms`() {
        val minDuration = OnboardingMotionSpec.computeCollapseDurationMs(
            travelDistancePx = 0f,
            viewportSpanPx = 2400f,
        )
        val landscapeDuration = OnboardingMotionSpec.computeCollapseDurationMs(
            travelDistancePx = 560f,
            viewportSpanPx = 2400f,
        )
        val portraitDuration = OnboardingMotionSpec.computeCollapseDurationMs(
            travelDistancePx = 1050f,
            viewportSpanPx = 2400f,
        )
        val maxDuration = OnboardingMotionSpec.computeCollapseDurationMs(
            travelDistancePx = 3000f,
            viewportSpanPx = 2400f,
        )

        assertEquals(420, minDuration)
        assertEquals(520, maxDuration)
        assertTrue(landscapeDuration in 420..520)
        assertTrue(portraitDuration in 420..520)
        assertTrue(portraitDuration > landscapeDuration)
    }

    @Test
    fun `input feedback policy suppresses errors while actively typing under 800ms`() {
        val invalid = UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_MISSING_SCHEME)

        val typingStart = GatewayInputFeedbackPolicy.evaluate(
            validation = invalid,
            isFocused = true,
            typingIdleMs = 0L,
            submitAttempted = false,
        )
        val typingMid = GatewayInputFeedbackPolicy.evaluate(
            validation = invalid,
            isFocused = true,
            typingIdleMs = 799L,
            submitAttempted = false,
        )

        assertFalse(typingStart.showErrorStyle)
        assertNull(typingStart.floatingBadgeText)
        assertFalse(typingMid.showErrorStyle)
        assertNull(typingMid.floatingBadgeText)
    }

    @Test
    fun `input feedback policy shows concise floating badge after 800ms pause or blur`() {
        val invalid = UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_MISSING_SCHEME)

        val paused = GatewayInputFeedbackPolicy.evaluate(
            validation = invalid,
            isFocused = true,
            typingIdleMs = 800L,
            submitAttempted = false,
        )
        val blurred = GatewayInputFeedbackPolicy.evaluate(
            validation = invalid,
            isFocused = false,
            typingIdleMs = 120L,
            submitAttempted = false,
        )

        assertTrue(paused.showErrorStyle)
        assertEquals("需 http:// 或 https://", paused.floatingBadgeText)
        assertTrue(blurred.showErrorStyle)
        assertEquals("需 http:// 或 https://", blurred.floatingBadgeText)
    }

    @Test
    fun `input feedback policy clears badge immediately when url becomes valid or empty`() {
        val valid = UrlValidationResult.Valid("https://hermes.example.com")
        val validFeedback = GatewayInputFeedbackPolicy.evaluate(
            validation = valid,
            isFocused = true,
            typingIdleMs = 2000L,
            submitAttempted = true,
        )
        assertFalse(validFeedback.showErrorStyle)
        assertNull(validFeedback.floatingBadgeText)

        val emptyIdle = GatewayInputFeedbackPolicy.evaluate(
            validation = UrlValidationResult.Empty,
            isFocused = false,
            typingIdleMs = 2000L,
            submitAttempted = false,
        )
        assertFalse(emptyIdle.showErrorStyle)
        assertNull(emptyIdle.floatingBadgeText)

        val emptySubmitted = GatewayInputFeedbackPolicy.evaluate(
            validation = UrlValidationResult.Empty,
            isFocused = false,
            typingIdleMs = 2000L,
            submitAttempted = true,
        )
        assertTrue(emptySubmitted.showErrorStyle)
        assertEquals(OnboardingStrings.VALIDATION_URL_EMPTY, emptySubmitted.floatingBadgeText)
    }
}
