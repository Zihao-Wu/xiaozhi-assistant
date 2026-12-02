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
 * 这里改成"窗口 + 自动滚动"：文字照常完整排版，视口只露出 [maxLines] 行，
 * 停 [pauseMs] 后匀速滚到底，再停留一会儿回到顶部循环。
 *
 * 滚动由内部状态机驱动，**不会**因为文本流式追加而重置位置
 * （追加时 maxValue 变大，上一轮滚完会接着滚新增的部分）。
 * 换了一轮新对话时通过 [resetKey] 回到顶部。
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
    pauseMs: Long = 1400L
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current

    // 视口高度按行高 × 行数换算，保证"露出几行"是确定的
    val viewportHeight = remember(lineHeight, maxLines) {
        (lineHeight.value * maxLines).dp
    }

    LaunchedEffect(resetKey) {
        scrollState.scrollTo(0)

        while (true) {
            delay(pauseMs)
            val max = scrollState.maxValue
            if (max <= 0) continue          // 一屏放得下，不滚

            val remaining = max - scrollState.value
            if (remaining <= 2) {
                // 已到底：停一会儿，回到顶部再看
                delay(pauseMs)
                scrollState.animateScrollTo(0, animationSpec = tween(400))
                continue
            }
            // 约 30dp/s 的阅读速度，短距离不至于一闪而过，长文也不会拖太久
            val distanceDp = with(density) { remaining.toDp().value }
            val duration = (distanceDp / 30f * 1000f).toInt().coerceIn(700, 8000)
            scrollState.animateScrollTo(
                value = scrollState.maxValue,
                animationSpec = tween(duration, easing = LinearEasing)
            )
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
