package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.core.CubicBezierEasing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import kotlin.math.roundToInt

/**
 * 引导页动画节拍与缓动配置（状态机与表现层共享的单一真相源）。
 */
internal object OnboardingMotionSpec {
    /** 开场主结构原地生长阶段时长（原点→基准轴→外框→桁架→铆点→H门拱→校平扫光） */
    const val INTRO_GROWTH_DURATION_MS = 1580

    /** 开场徽标从中央位移至左上角/左展板的时长区间（按位移距离线性插值） */
    const val INTRO_COLLAPSE_MIN_DURATION_MS = 420
    const val INTRO_COLLAPSE_MAX_DURATION_MS = 520

    /** 表单工作区相对位移段起始的错峰延迟与显影时长 */
    const val INTRO_REVEAL_DELAY_MS = 140L
    const val INTRO_REVEAL_DURATION_MS = 340

    /** 位移与落位缓动：起手快、收尾缓，避免默认 FastOutSlowIn 的粘滞感 */
    val CollapseEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val RevealEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** 登录脉冲波单波时长与波间固定间隔 */
    const val WAVE_DURATION_MS = 900
    const val WAVE_INTERVAL_MS = 250
    const val WAVE_CYCLE_MS = WAVE_DURATION_MS + WAVE_INTERVAL_MS

    /** 单周期内波形处于扩散态的占比（900 / 1150） */
    val WAVE_ACTIVE_FRACTION: Float = WAVE_DURATION_MS.toFloat() / WAVE_CYCLE_MS.toFloat()

    /** 进入主屏前必须累计播满的最少波次 */
    const val MIN_WAVES_BEFORE_ENTER = 3

    /** 脉冲波向外扩散缓动 */
    val WaveSpreadEasing = CubicBezierEasing(0.18f, 0.88f, 0.32f, 1f)

    /** 脉冲波满足 gate 后向中心合拢增亮的时长与缓动 */
    const val CONVERGE_DURATION_MS = 320
    val WaveConvergeEasing = CubicBezierEasing(0.32f, 0f, 0.2f, 1f)

    /** 合拢完成后引导页退场 + 主界面淡入的总衔接时长（ms） */
    const val EXIT_TRANSITION_DURATION_MS = 380
    const val EXIT_ONBOARDING_FADE_MS = 240
    const val EXIT_ONBOARDING_TRANSFORM_MS = 260
    const val EXIT_MAIN_ENTER_DELAY_MS = 100
    const val EXIT_MAIN_ENTER_DURATION_MS = 280
    val ExitOnboardingFadeEasing = CubicBezierEasing(0.4f, 0f, 0.8f, 1f)
    val ExitTransformEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** 输入校验错误浮窗的防抖静默期（距上次按键小于 800ms 且未失焦时不报错） */
    const val INPUT_ERROR_DEBOUNCE_MS = 800L

    /**
     * 按徽标起止位移距离计算坍缩段时长，严格落在 [420, 520]ms 区间。
     */
    fun computeCollapseDurationMs(
        travelDistancePx: Float,
        viewportSpanPx: Float,
    ): Int {
        if (viewportSpanPx <= 0f || travelDistancePx <= 0f) {
            return INTRO_COLLAPSE_MIN_DURATION_MS
        }
        val ratio = (travelDistancePx / (viewportSpanPx * 0.65f)).coerceIn(0f, 1f)
        val raw = INTRO_COLLAPSE_MIN_DURATION_MS +
            (INTRO_COLLAPSE_MAX_DURATION_MS - INTRO_COLLAPSE_MIN_DURATION_MS) * ratio
        return raw.roundToInt().coerceIn(
            INTRO_COLLAPSE_MIN_DURATION_MS,
            INTRO_COLLAPSE_MAX_DURATION_MS,
        )
    }
}

/**
 * 进主屏前的三波门控纯函数：
 * 网络就绪且累计播满至少 [minWaves] 波（默认 3 波）时返回 true。
 */
internal fun shouldEnterMain(
    connectionReady: Boolean,
    wavesCompleted: Int,
    minWaves: Int = OnboardingMotionSpec.MIN_WAVES_BEFORE_ENTER,
): Boolean = connectionReady && wavesCompleted >= minWaves

/**
 * 登录按钮脉冲波与主屏退场衔接的阶段定义。
 */
internal enum class LoginWavePhase {
    IDLE,
    PULSING,
    CONVERGING,
    EXITING,
    COMPLETED,
}

/**
 * 登录连接节拍可观察状态：
 * - [waveIndex] 由波次动画驱动（1-based，第 1 波为 1），不由网络回调驱动；
 * - [wavesCompleted] 记录已完整播完的波数；
 * - [waveInProgress] 标记当前这一波是否仍在播（保证就绪后先播完当前波）。
 */
internal data class LoginWaveState(
    val phase: LoginWavePhase = LoginWavePhase.IDLE,
    val stage: HermesOnboardingProgress? = null,
    val waveIndex: Int = 0,
    val wavesCompleted: Int = 0,
    val waveInProgress: Boolean = false,
    val connectionReady: Boolean = false,
    val sessionId: Int = 0,
) {
    val isBusy: Boolean
        get() = phase != LoginWavePhase.IDLE

    val isPulsing: Boolean
        get() = phase == LoginWavePhase.PULSING

    val isConverging: Boolean
        get() = phase == LoginWavePhase.CONVERGING

    val isExitingOrCompleted: Boolean
        get() = phase == LoginWavePhase.EXITING || phase == LoginWavePhase.COMPLETED
}

/**
 * 登录连接脉冲波状态机：
 * 将"至少三波 + 等当前波播完 → 320ms 合拢 → 380ms 退场入主屏"的节拍从 UI 解耦，
 * 所有状态迁移均可在 JVM 单测中无 Android 依赖直接验证。
 */
internal class LoginWaveStateMachine(
    private val minWaves: Int = OnboardingMotionSpec.MIN_WAVES_BEFORE_ENTER,
) {
    private val _state = MutableStateFlow(LoginWaveState())
    val state: StateFlow<LoginWaveState> = _state.asStateFlow()

    val currentState: LoginWaveState
        get() = _state.value

    /** 开始连接：启动第 1 波动画，重置完成计数与就绪标记。 */
    fun startConnecting() {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.IDLE) return@update prev
            LoginWaveState(
                phase = LoginWavePhase.PULSING,
                stage = HermesOnboardingProgress.HANDSHAKING,
                waveIndex = 1,
                wavesCompleted = 0,
                waveInProgress = true,
                connectionReady = false,
                sessionId = prev.sessionId + 1,
            )
        }
    }

    /** 仅更新阶段文字标签，不驱动波次递增、不绕过三波门控。 */
    fun onStageChanged(stage: HermesOnboardingProgress) {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.PULSING) return@update prev
            prev.copy(stage = stage)
        }
    }

    /** 动画侧开始新一波（上一波已结束且间隔期走完）。 */
    fun onWaveStarted() {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.PULSING || prev.waveInProgress) return@update prev
            prev.copy(
                waveIndex = prev.waveIndex + 1,
                waveInProgress = true,
            )
        }
    }

    /** 动画侧当前这一波播完（900ms 扩散完成）。若满足门控则立即进入合拢态。 */
    fun onWaveCompleted() {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.PULSING) return@update prev
            val nextCompleted = prev.wavesCompleted + 1
            val nextPhase = if (shouldEnterMain(prev.connectionReady, nextCompleted, minWaves)) {
                LoginWavePhase.CONVERGING
            } else {
                LoginWavePhase.PULSING
            }
            prev.copy(
                phase = nextPhase,
                wavesCompleted = nextCompleted,
                waveInProgress = false,
            )
        }
    }

    /**
     * 网络链路进入 READY：
     * - 若当前波仍在播或累计完成波数不足 [minWaves]，保持 [LoginWavePhase.PULSING]，绝不截断当前波；
     * - 若恰好处于波末间隙且累计已满 [minWaves] 波，立即进入 [LoginWavePhase.CONVERGING]。
     */
    fun onConnectionReady() {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.PULSING) return@update prev
            val canConvergeNow = !prev.waveInProgress &&
                shouldEnterMain(connectionReady = true, wavesCompleted = prev.wavesCompleted, minWaves = minWaves)
            prev.copy(
                phase = if (canConvergeNow) LoginWavePhase.CONVERGING else LoginWavePhase.PULSING,
                stage = HermesOnboardingProgress.READY,
                connectionReady = true,
            )
        }
    }

    /** 320ms 合拢动画播完，进入引导页淡出 + 主屏淡入衔接态。 */
    fun onConvergenceFinished() {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.CONVERGING) return@update prev
            prev.copy(phase = LoginWavePhase.EXITING)
        }
    }

    /** 380ms 退场衔接播完，标记完成。 */
    fun onExitTransitionFinished() {
        _state.update { prev ->
            if (prev.phase != LoginWavePhase.EXITING) return@update prev
            prev.copy(phase = LoginWavePhase.COMPLETED)
        }
    }

    /** 连接失败：退回空闲可重试态。 */
    fun onConnectionFailed() {
        _state.update { prev ->
            LoginWaveState(sessionId = prev.sessionId)
        }
    }
}

/**
 * 网关输入框浮窗提示与错误态的评估结果。
 */
internal data class GatewayInputFeedback(
    val showErrorStyle: Boolean,
    val floatingBadgeText: String?,
)

/**
 * 网关输入框延迟校验策略（纯函数）：
 * - 输入合法：浮窗立即消失、无错误态；
 * - 用户正在输入（保持焦点且距上次按键 < 800ms 且未触发提交）：不显示错误也不弹浮窗；
 * - 失焦、停顿 >= 800ms 或主动提交且内容非法：显示极短错误浮窗。
 */
internal object GatewayInputFeedbackPolicy {
    fun evaluate(
        validation: UrlValidationResult,
        isFocused: Boolean,
        typingIdleMs: Long,
        submitAttempted: Boolean,
    ): GatewayInputFeedback {
        return when (validation) {
            is UrlValidationResult.Valid -> GatewayInputFeedback(
                showErrorStyle = false,
                floatingBadgeText = null,
            )
            UrlValidationResult.Empty -> if (submitAttempted) {
                GatewayInputFeedback(
                    showErrorStyle = true,
                    floatingBadgeText = OnboardingStrings.VALIDATION_URL_EMPTY,
                )
            } else {
                GatewayInputFeedback(
                    showErrorStyle = false,
                    floatingBadgeText = null,
                )
            }
            is UrlValidationResult.Invalid -> {
                val activelyTyping = isFocused &&
                    typingIdleMs < OnboardingMotionSpec.INPUT_ERROR_DEBOUNCE_MS
                if (activelyTyping && !submitAttempted) {
                    GatewayInputFeedback(
                        showErrorStyle = false,
                        floatingBadgeText = null,
                    )
                } else {
                    GatewayInputFeedback(
                        showErrorStyle = true,
                        floatingBadgeText = validation.message,
                    )
                }
            }
        }
    }

    fun evaluate(
        validation: UrlValidationResult,
        isFocused: Boolean,
        hasTypingSettled: Boolean,
        submitAttempted: Boolean,
    ): GatewayInputFeedback = evaluate(
        validation = validation,
        isFocused = isFocused,
        typingIdleMs = if (hasTypingSettled) OnboardingMotionSpec.INPUT_ERROR_DEBOUNCE_MS else 0L,
        submitAttempted = submitAttempted,
    )
}
