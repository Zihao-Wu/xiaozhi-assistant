package com.lumi.assistant.ui.content

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.res.Configuration
import com.lumi.assistant.model.WeatherState
import com.lumi.assistant.ui.components.WeatherDisplay
import com.lumi.assistant.ui.utils.getCurrentDate
import com.lumi.assistant.ui.utils.getCurrentTime
import kotlinx.coroutines.delay

/**
 * 待机模式内容：时间 + 日期 + 天气
 *
 * 字号按可用宽度自适应：原先竖屏写死 140sp，在 720p 手机上 "23:04" 会超出屏宽被裁切，
 * 并与其它元素重叠。这里改为按容器宽度推算，任何屏幕都不会溢出。
 */
@Composable
fun IdleModeContent(
    weatherState: WeatherState,
    modifier: Modifier = Modifier
) {
    // 当前时间（每秒更新）
    var currentTime by remember { mutableStateOf(getCurrentTime()) }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime = getCurrentTime()
            delay(1000) // 每秒更新一次
        }
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val currentDate = getCurrentDate()

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthDp = maxWidth.value

        if (isLandscape) {
            // 横屏：时间在左，日期与天气在右
            val clockSize = (widthDp * 0.20f).coerceIn(48f, 120f)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentTime,
                    fontSize = clockSize.sp,
                    fontWeight = FontWeight.Light,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    letterSpacing = (clockSize * 0.03f).sp
                )

                Column(
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = currentDate,
                        fontSize = (clockSize * 0.26f).coerceIn(16f, 30f).sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.9f),
                        maxLines = 1
                    )

                    WeatherDisplay(
                        weatherState = weatherState,
                        textColor = Color.White,
                        iconSize = (clockSize * 0.42f).toInt().coerceIn(28, 56),
                        temperatureFontSize = (clockSize * 0.30f).coerceIn(20f, 36f).sp,
                        descriptionFontSize = (clockSize * 0.17f).coerceIn(13f, 20f).sp
                    )
                }
            }
        } else {
            // 竖屏：上下居中排列
            val clockSize = (widthDp * 0.29f).coerceIn(40f, 112f)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = currentTime,
                    fontSize = clockSize.sp,
                    fontWeight = FontWeight.Light,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                    letterSpacing = (clockSize * 0.03f).sp
                )

                Spacer(Modifier.height(12.dp))

                Text(
                    text = currentDate,
                    fontSize = (clockSize * 0.21f).coerceIn(14f, 26f).sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(20.dp))

                WeatherDisplay(
                    weatherState = weatherState,
                    textColor = Color.White,
                    iconSize = (clockSize * 0.40f).toInt().coerceIn(28, 52),
                    temperatureFontSize = (clockSize * 0.32f).coerceIn(22f, 38f).sp,
                    descriptionFontSize = (clockSize * 0.18f).coerceIn(14f, 22f).sp
                )
            }
        }
    }
}
