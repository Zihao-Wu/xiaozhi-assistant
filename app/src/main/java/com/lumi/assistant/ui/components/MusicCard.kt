package com.lumi.assistant.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.assistant.model.MusicInfo
import kotlin.math.min

/**
 * 音乐播放卡片。
 *
 * 小智放音乐时，界面上原本只有一句"小智正在回答…"，看不出在放什么、放到哪了。
 * 这里给一张媒体卡：封面、歌名、歌手、进度与已播时长。
 *
 * 协议不下发总时长，所以：
 * - 有 duration 时画确定进度；
 * - 没有时只画一个缓慢循环的"在播"指示条 + 已播时长，
 *   不硬造一个会走到底的假进度（那会让人以为快放完了）。
 */
@Composable
fun MusicCard(
    music: MusicInfo,
    modifier: Modifier = Modifier
) {
    val accent = Color(0xFF8B9DC3)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.07f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VinylCover(playing = music.isPlaying)

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = music.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = music.artist.ifBlank { "小智正在为你播放" },
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.55f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // 歌词：服务端有下发就显示一行，放不下自动横向滚动
                    if (music.lyric.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        MarqueeText(
                            text = music.lyric,
                            fontSize = 12.sp,
                            color = accent.copy(alpha = 0.95f),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                // 演奏中的小竖条：比静态图标更能表达"正在出声"
                PlayingBars(active = music.isPlaying, color = accent)
            }

            Spacer(Modifier.height(9.dp))

            ProgressRow(music = music, accent = accent)
        }
    }
}

/** 旋转的唱片封面 */
@Composable
private fun VinylCover(playing: Boolean) {
    val transition = rememberInfiniteTransition()
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(5200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF3D4A63), Color(0xFF1E2534))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = min(size.width, size.height) * 0.40f
            val angle = if (playing) spin else 0f

            // 唱片纹路 + 中心标签，随角度旋转
            repeat(3) { i ->
                drawCircle(
                    color = Color.White.copy(alpha = 0.10f - i * 0.02f),
                    radius = r * (1f - i * 0.22f),
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.2f)
                )
            }
            val rad = Math.toRadians(angle.toDouble())
            val dotX = cx + (r * 0.62f * Math.cos(rad)).toFloat()
            val dotY = cy + (r * 0.62f * Math.sin(rad)).toFloat()
            drawCircle(Color(0xFF6EE7B7).copy(alpha = 0.9f), radius = r * 0.26f, center = Offset(dotX, dotY))
            drawCircle(Color(0xFF1B2130), radius = r * 0.13f, center = Offset(cx, cy))
        }
    }
}

/** 播放中的三根跳动竖条 */
@Composable
private fun PlayingBars(active: Boolean, color: Color) {
    val transition = rememberInfiniteTransition()
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(18.dp)
    ) {
        repeat(3) { i ->
            val wave = if (active) {
                val p = ((phase + i * 0.22f) % 1f)
                (0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin(p * Math.PI.toFloat())))
            } else 0.35f
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((18 * wave).dp)
                    .background(color.copy(alpha = if (active) 0.85f else 0.3f), RoundedCornerShape(2.dp))
            )
        }
    }
}

/** 进度行：左已播、右总时长 */
@Composable
private fun ProgressRow(music: MusicInfo, accent: Color) {
    val transition = rememberInfiniteTransition()
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = formatMs(music.positionMs),
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.55f)
        )
        Spacer(Modifier.width(8.dp))

        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
        ) {
            val h = size.height
            val w = size.width
            val cy = h / 2f

            drawLine(
                color = Color.White.copy(alpha = 0.14f),
                start = Offset(0f, cy),
                end = Offset(w, cy),
                strokeWidth = h,
                cap = StrokeCap.Round
            )

            if (music.hasDuration) {
                val p = (music.positionMs.toFloat() / music.durationMs).coerceIn(0f, 1f)
                drawLine(
                    color = accent,
                    start = Offset(0f, cy),
                    end = Offset(w * p, cy),
                    strokeWidth = h,
                    cap = StrokeCap.Round
                )
                drawCircle(accent, radius = h * 1.1f, center = Offset(w * p, cy))
            } else {
                // 总时长未知：一段来回滑动的短条，表示"还在放"，不表示进度
                val barW = w * 0.22f
                val x = (w - barW) * (0.5f - 0.5f * kotlin.math.cos(sweep * Math.PI.toFloat() * 2f))
                drawLine(
                    color = accent.copy(alpha = 0.85f),
                    start = Offset(x, cy),
                    end = Offset(x + barW, cy),
                    strokeWidth = h,
                    cap = StrokeCap.Round
                )
            }
        }

        Spacer(Modifier.width(8.dp))
        Text(
            text = if (music.hasDuration) formatMs(music.durationMs) else "--:--",
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.4f)
        )
    }
}

private fun formatMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val m = total / 60
    val s = total % 60
    return "%d:%02d".format(m, s)
}
