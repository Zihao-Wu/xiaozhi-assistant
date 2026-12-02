package com.lumi.assistant.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 固定高度、超长内容自动纵向滚动的文本块。
 *
 * 场景：小智一次会连说三五句（读长文、讲步骤），底部对话区给不了那么高，
 * 之前用 maxLines + Ellipsis 直接把后半段截掉，用户永远看不到结论。
 * 这里改成"窗口 + 自动滚动"：文字照常完整排版，视口只露出 [maxLines] 行。
 *
 * 服务端是**按句**下发的（tts.sentence 逐句到达，客户端拼成同一条消息），
 * 所以滚动只有一条规则：**只往下跟，永不回头**。
 *
 * - [streaming] = true：新句子不断把 maxValue 推大，视口平滑跟着走；
 * - [streaming] = false：把最后一句跟到底后就定格，不再移动
 *   （不会回顶部重放，用户手动翻看也不会被拽回去）；
 * - 只有 [resetKey] 变化——也就是换成另一条新消息——才回到顶部重新开始。
 */
@Composable
fun AutoScrollText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 16.sp,
    lineHeight: TextUnit = 23.sp,
    color: Color = Color.White,
    fontWeight: FontWeight = FontWeight.Normal,
    maxLines: Int = 3,
    resetKey: Any? = null,
    streaming: Boolean = false
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    // 用 State 读取，避免把 streaming 当作 effect key 导致每来一句就重启滚动
    val liveState = rememberUpdatedState(streaming)

    // 视口高度按行高 × 行数换算，保证"露出几行"是确定的
    val viewportHeight = remember(lineHeight, maxLines) {
        (lineHeight.value * maxLines).dp
    }

    LaunchedEffect(resetKey) {
        // 只有"换了一条新消息"（resetKey 变化）才回到顶部。
        // 同一轮里无论生成中还是说完，都只朝底部跟随，绝不回头。
        scrollState.scrollTo(0)
        var settled = false

        while (true) {
            val live = liveState.value
            // 生成中反应快一点，结束后低频检查即可
            delay(if (live) 200L else 600L)

            // 这一轮已经收尾（说完 + 已跟到底）：不再移动，
            // 用户手动往上翻也不用担心被拽回底部。
            if (settled) continue

            val max = scrollState.maxValue
            if (max <= 0) continue                 // 一屏放得下，不滚

            val remaining = max - scrollState.value
            if (remaining > 2) {
                // 有新内容在下面：跟上去。生成中跟得更快，避免落后于朗读进度。
                val distanceDp = with(density) { remaining.toDp().value }
                val speed = if (live) 55f else 40f
                val duration = (distanceDp / speed * 1000f).toInt().coerceIn(240, 8000)
                scrollState.animateScrollTo(
                    value = scrollState.maxValue,
                    animationSpec = tween(duration, easing = LinearEasing)
                )
                continue
            }

            // 到底了：还在出字就继续等下一句；不再出字就定格在这里
            if (!live) settled = true
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(viewportHeight)
            .clipToBounds()
    ) {
        Text(
            text = text,
            fontSize = fontSize,
            lineHeight = lineHeight,
            color = color,
            fontWeight = fontWeight,
            maxLines = Int.MAX_VALUE,
            modifier = Modifier.verticalScroll(scrollState)
        )
    }
}

/**
 * 单行、超宽内容自动横向滚动的文本（跑马灯）。
 *
 * 用于媒体卡的歌词行：一行歌词往往比卡片宽，省略号会让人看不到后半句。
 * 放得下就不动，放不下才从左滚到右、回到起点循环——避免短文本也在飘。
 */
@Composable
fun MarqueeText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.sp,
    color: Color = Color.White,
    fontWeight: FontWeight = FontWeight.Normal,
    pauseMs: Long = 1200L
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current

    LaunchedEffect(text) {
        scrollState.scrollTo(0)
        // 等一帧测量完成：maxValue > 0 才说明内容真的超出视口
        val overflow = withTimeoutOrNull(1200L) {
            snapshotFlow { scrollState.maxValue }.first { it > 0 }
        }
        if (overflow == null) return@LaunchedEffect

        while (true) {
            delay(pauseMs)
            val distanceDp = with(density) { scrollState.maxValue.toDp().value }
            val duration = (distanceDp / 26f * 1000f).toInt().coerceIn(900, 6000)
            scrollState.animateScrollTo(
                value = scrollState.maxValue,
                animationSpec = tween(duration, easing = LinearEasing)
            )
            delay(pauseMs)
            scrollState.animateScrollTo(0, animationSpec = tween(400))
        }
    }

    Box(modifier = modifier.clipToBounds()) {
        Text(
            text = text,
            fontSize = fontSize,
            color = color,
            fontWeight = fontWeight,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.horizontalScroll(scrollState)
        )
    }
}
