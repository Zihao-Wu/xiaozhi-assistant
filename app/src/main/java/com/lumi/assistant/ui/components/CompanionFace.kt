package com.lumi.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * 小智的角色表情。
 *
 * 待机界面原本只有时钟、日期、天气，看不出设备"是活的还是在发呆"；
 * 这里在画面中间画一个会呼吸、会眨眼、会随着状态变表情的角色，
 * 让"在听 / 在想 / 在说 / 断线"这几种状态在远距离也能一眼分辨。
 *
 * 全部用 Canvas 手绘，不依赖 emoji —— 这台 Android 6 设备缺字形，
 * 之前用 emoji 在屏幕上会渲染成豆腐块。
 */
enum class CompanionMood {
    IDLE,       // 待机：闭着半眼、轻轻呼吸
    LISTENING,  // 在听：睁大眼睛、周围有声波
    THINKING,   // 思考：眼睛看向一侧
    SPEAKING,   // 说话：笑眼 + 嘴巴开合
    OFFLINE     // 离线：灰掉、眼睛变成横线
}

private data class MoodPalette(
    val faceTop: Color,
    val faceBottom: Color,
    val halo: Color,
    val feature: Color,   // 眼睛/嘴巴颜色
    val blush: Color
)

private fun paletteOf(mood: CompanionMood): MoodPalette = when (mood) {
    CompanionMood.IDLE -> MoodPalette(
        faceTop = Color(0xFF6B7A90), faceBottom = Color(0xFF39424F),
        halo = Color(0xFF7E8CA3), feature = Color(0xFFF2F5F9),
        blush = Color(0x33FF8FA3)
    )
    CompanionMood.LISTENING -> MoodPalette(
        faceTop = Color(0xFF57D9A3), faceBottom = Color(0xFF1D7A57),
        halo = Color(0xFF4ADE80), feature = Color(0xFFFFFFFF),
        blush = Color(0x44FF8FA3)
    )
    CompanionMood.THINKING -> MoodPalette(
        faceTop = Color(0xFF8095E0), faceBottom = Color(0xFF3A4A8A),
        halo = Color(0xFF8FA6F0), feature = Color(0xFFF4F6FF),
        blush = Color(0x3AFF9EB5)
    )
    CompanionMood.SPEAKING -> MoodPalette(
        faceTop = Color(0xFF63B4F0), faceBottom = Color(0xFF2A5F8F),
        halo = Color(0xFF60A5FA), feature = Color(0xFFFFFFFF),
        blush = Color(0x44FF9EB5)
    )
    CompanionMood.OFFLINE -> MoodPalette(
        faceTop = Color(0xFF5C5C5C), faceBottom = Color(0xFF333333),
        halo = Color(0xFF6B6B6B), feature = Color(0xFFBDBDBD),
        blush = Color(0x22FFFFFF)
    )
}

@Composable
fun CompanionFace(
    mood: CompanionMood,
    modifier: Modifier = Modifier,
    /** 0..1 的实时音量，让"在听"时的光晕跟随说话强弱 */
    level: Float = 0f
) {
    val transition = rememberInfiniteTransition()

    // 呼吸：整体轻微缩放
    val breath by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.035f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        )
    )

    // 上下浮动
    val bob by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        )
    )

    // 眨眼：一个周期里只在末尾 6% 的时间闭眼
    val blinkPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(4600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    // 说话时的口型节奏
    val talkPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(340, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    // 光晕脉冲
    val haloPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (mood == CompanionMood.SPEAKING) 1100 else 2100,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        )
    )

    val palette = paletteOf(mood)
    val blinkClosed = blinkPhase > 0.94f

    Canvas(modifier = modifier) {
        val unit = min(size.width, size.height)
        val radius = unit * 0.355f * breath
        val cx = size.width / 2f
        val cy = size.height / 2f + bob * unit * 0.012f

        drawHalo(
            cx = cx, cy = cy, radius = radius,
            palette = palette,
            phase = haloPhase,
            boosted = mood == CompanionMood.LISTENING || mood == CompanionMood.SPEAKING,
            level = level
        )

        drawHead(cx, cy, radius, palette)
        drawBlush(cx, cy, radius, palette)
        drawEyes(cx, cy, radius, palette, mood, blinkClosed, talkPhase)
        drawMouth(cx, cy, radius, palette, mood, talkPhase)

        if (mood == CompanionMood.LISTENING) {
            drawSoundWaves(cx, cy, radius, palette, haloPhase)
        }
        if (mood == CompanionMood.THINKING) {
            drawThinkingDots(cx, cy, radius, palette, haloPhase)
        }
    }
}

/** 背景光晕：两层同心圆，随相位扩散 */
private fun DrawScope.drawHalo(
    cx: Float, cy: Float, radius: Float,
    palette: MoodPalette,
    phase: Float,
    boosted: Boolean,
    level: Float
) {
    val baseAlpha = if (boosted) 0.20f + 0.18f * level else 0.13f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.halo.copy(alpha = baseAlpha),
                palette.halo.copy(alpha = 0f)
            ),
            center = Offset(cx, cy),
            radius = radius * 1.75f
        ),
        radius = radius * 1.75f,
        center = Offset(cx, cy)
    )
    // 扩散环
    val ringRadius = radius * (1.15f + 0.55f * phase)
    drawCircle(
        color = palette.halo.copy(alpha = (1f - phase) * 0.28f),
        radius = ringRadius,
        center = Offset(cx, cy),
        style = Stroke(width = radius * 0.045f)
    )
}

private fun DrawScope.drawHead(cx: Float, cy: Float, radius: Float, palette: MoodPalette) {
    // 落地阴影，让角色"站"在画面上而不是飘着
    drawOval(
        color = Color.Black.copy(alpha = 0.35f),
        topLeft = Offset(cx - radius * 0.75f, cy + radius * 0.94f),
        size = Size(radius * 1.5f, radius * 0.22f)
    )
    drawCircle(
        brush = Brush.verticalGradient(
            colors = listOf(palette.faceTop, palette.faceBottom),
            startY = cy - radius,
            endY = cy + radius
        ),
        radius = radius,
        center = Offset(cx, cy)
    )
    // 顶部高光，增加立体感
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = 0.22f), Color.Transparent),
            center = Offset(cx - radius * 0.30f, cy - radius * 0.42f),
            radius = radius * 0.75f
        ),
        radius = radius * 0.75f,
        center = Offset(cx - radius * 0.30f, cy - radius * 0.42f)
    )
}

private fun DrawScope.drawBlush(cx: Float, cy: Float, radius: Float, palette: MoodPalette) {
    val r = radius * 0.15f
    drawCircle(palette.blush, radius = r, center = Offset(cx - radius * 0.52f, cy + radius * 0.24f))
    drawCircle(palette.blush, radius = r, center = Offset(cx + radius * 0.52f, cy + radius * 0.24f))
}

/**
 * 眼睛：五种表情各画法不同
 * - 待机：半睁（竖向压扁，显得放松）
 * - 在听：睁大
 * - 思考：瞳孔偏右上
 * - 说话：弯成月牙（笑眼）
 * - 离线：横线
 */
private fun DrawScope.drawEyes(
    cx: Float, cy: Float, radius: Float,
    palette: MoodPalette,
    mood: CompanionMood,
    blinkClosed: Boolean,
    talkPhase: Float
) {
    val eyeDx = radius * 0.36f
    val eyeCy = cy - radius * 0.10f
    val baseRx = radius * 0.115f
    val baseRy = radius * 0.145f

    if (mood == CompanionMood.OFFLINE) {
        // 离线：两条短横线
        val w = radius * 0.16f
        val sw = radius * 0.045f
        drawLine(palette.feature, Offset(cx - eyeDx - w, eyeCy), Offset(cx - eyeDx + w, eyeCy), sw, StrokeCap.Round)
        drawLine(palette.feature, Offset(cx + eyeDx - w, eyeCy), Offset(cx + eyeDx + w, eyeCy), sw, StrokeCap.Round)
        return
    }

    if (mood == CompanionMood.SPEAKING || blinkClosed) {
        // 笑眼 / 眨眼：向上拱的弧线
        val w = baseRx * 1.35f
        val h = baseRy * 0.85f
        val sw = radius * 0.042f
        drawArc(
            color = palette.feature,
            startAngle = 200f, sweepAngle = 140f, useCenter = false,
            topLeft = Offset(cx - eyeDx - w, eyeCy - h * 0.4f),
            size = Size(w * 2f, h),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        drawArc(
            color = palette.feature,
            startAngle = 200f, sweepAngle = 140f, useCenter = false,
            topLeft = Offset(cx + eyeDx - w, eyeCy - h * 0.4f),
            size = Size(w * 2f, h),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        return
    }

    val ry = when (mood) {
        CompanionMood.LISTENING -> baseRy * 1.18f
        CompanionMood.IDLE -> baseRy * 0.72f
        else -> baseRy
    }
    val rx = when (mood) {
        CompanionMood.LISTENING -> baseRx * 1.12f
        else -> baseRx
    }

    // 思考时瞳孔看向右上，并轻微摆动
    val lookX = if (mood == CompanionMood.THINKING) radius * 0.035f + sin(talkPhase * 6.28f) * radius * 0.012f else 0f
    val lookY = if (mood == CompanionMood.THINKING) -radius * 0.028f else 0f

    listOf(cx - eyeDx, cx + eyeDx).forEach { ex ->
        drawOval(
            color = palette.feature,
            topLeft = Offset(ex - rx, eyeCy - ry),
            size = Size(rx * 2f, ry * 2f)
        )
        // 高光点：让眼睛有神
        drawCircle(
            color = Color.White.copy(alpha = 0.85f),
            radius = rx * 0.32f,
            center = Offset(ex + rx * 0.30f + lookX, eyeCy - ry * 0.32f + lookY)
        )
    }
}

/** 嘴巴：待机微笑、在听小圆口、思考短横、说话开合 */
private fun DrawScope.drawMouth(
    cx: Float, cy: Float, radius: Float,
    palette: MoodPalette,
    mood: CompanionMood,
    talkPhase: Float
) {
    val my = cy + radius * 0.34f
    val sw = radius * 0.045f

    when (mood) {
        CompanionMood.SPEAKING -> {
            // 开合：0.55~1 之间振荡，看着像在讲话
            val open = 0.55f + 0.45f * abs(sin(talkPhase * Math.PI.toFloat() * 2f))
            val w = radius * 0.16f
            val h = radius * 0.20f * open
            drawOval(
                color = palette.feature.copy(alpha = 0.92f),
                topLeft = Offset(cx - w, my - h * 0.5f),
                size = Size(w * 2f, h)
            )
        }
        CompanionMood.LISTENING -> {
            val r = radius * 0.085f
            drawCircle(palette.feature.copy(alpha = 0.92f), radius = r, center = Offset(cx, my))
        }
        CompanionMood.THINKING -> {
            val w = radius * 0.10f
            drawLine(
                color = palette.feature.copy(alpha = 0.9f),
                start = Offset(cx - w, my), end = Offset(cx + w, my),
                strokeWidth = sw, cap = StrokeCap.Round
            )
        }
        CompanionMood.OFFLINE -> {
            val w = radius * 0.12f
            drawLine(
                color = palette.feature.copy(alpha = 0.7f),
                start = Offset(cx - w, my), end = Offset(cx + w, my),
                strokeWidth = sw, cap = StrokeCap.Round
            )
        }
        CompanionMood.IDLE -> {
            // 微笑：下半圆弧
            val w = radius * 0.20f
            drawArc(
                color = palette.feature.copy(alpha = 0.9f),
                startAngle = 25f, sweepAngle = 130f, useCenter = false,
                topLeft = Offset(cx - w, my - w * 0.75f),
                size = Size(w * 2f, w * 1.5f),
                style = Stroke(width = sw, cap = StrokeCap.Round)
            )
        }
    }
}

/** 在听：头两侧画三圈声波，由内向外扩散 */
private fun DrawScope.drawSoundWaves(
    cx: Float, cy: Float, radius: Float,
    palette: MoodPalette,
    phase: Float
) {
    repeat(3) { i ->
        val p = ((phase + i / 3f) % 1f)
        val r = radius * (1.05f + 0.42f * p)
        val alpha = (1f - p) * 0.35f
        listOf(-1f, 1f).forEach { side ->
            drawArc(
                color = palette.halo.copy(alpha = alpha),
                startAngle = if (side < 0) 120f else -60f,
                sweepAngle = 120f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = radius * 0.04f, cap = StrokeCap.Round)
            )
        }
    }
}

/** 思考：右上角三个跳动的点 */
private fun DrawScope.drawThinkingDots(
    cx: Float, cy: Float, radius: Float,
    palette: MoodPalette,
    phase: Float
) {
    repeat(3) { i ->
        val p = ((phase + i * 0.25f) % 1f)
        val lift = sin(p * Math.PI.toFloat()) * radius * 0.10f
        drawCircle(
            color = palette.feature.copy(alpha = 0.35f + 0.5f * sin(p * Math.PI.toFloat()).coerceAtLeast(0f)),
            radius = radius * 0.05f,
            center = Offset(
                cx + radius * (0.86f + i * 0.17f),
                cy - radius * 0.72f - lift
            )
        )
    }
}
