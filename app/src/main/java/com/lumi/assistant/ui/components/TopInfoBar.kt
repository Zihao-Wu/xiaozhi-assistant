package com.lumi.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.assistant.R
import com.lumi.assistant.model.WeatherState
import com.lumi.assistant.ui.utils.getCurrentDate
import com.lumi.assistant.ui.utils.getCurrentTime
import com.lumi.assistant.utils.WeatherIconUtils
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/**
 * 顶部信息条：左侧时间+日期，右侧天气 / 连接状态 / 设置。
 *
 * 时间与天气放在同一行、同一字重级别：之前天气是一行 12sp 的小字挤在日期下面，
 * 远看只能认出时间，天气等于没有。现在温度按时间同字号（30sp）排，
 * 一眼扫过去就能同时读到"几点"和"多少度"。
 *
 * 这里不再自己加状态栏内边距——应用是全屏的，状态栏已经隐藏，
 * 再加一份 inset 会在顶部留出一条谁也用不上的空白。
 */
@Composable
fun TopInfoBar(
    weatherState: WeatherState,
    internetConnected: Boolean,
    serverConnected: Boolean,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var currentTime by remember { mutableStateOf(getCurrentTime()) }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime = getCurrentTime()
            delay(1000)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 8.dp, top = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左：时间（大字）+ 日期（小字，压在时间下方，不额外占一行宽度）
        Column {
            Text(
                text = currentTime,
                fontSize = 30.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.Light,
                color = Color.White,
                maxLines = 1,
                letterSpacing = 1.sp
            )
            Text(
                text = getCurrentDate(),
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.5f),
                maxLines = 1
            )
        }

        // 右：天气 + 连接圆点 + 设置
        Row(verticalAlignment = Alignment.CenterVertically) {
            BigWeather(weatherState)

            Spacer(Modifier.width(10.dp))

            // 单点表达整体链路：两个都通=绿，只有一个=橙，全断=灰
            StatusDot(
                internetConnected = internetConnected,
                serverConnected = serverConnected
            )

            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = "设置",
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier
                    .size(44.dp)
                    .clickable { onNavigateToSettings() }
                    .padding(12.dp)
            )
        }
    }
}

/** 连接状态圆点：绿=都通，橙=部分通，灰=都断 */
@Composable
private fun StatusDot(internetConnected: Boolean, serverConnected: Boolean) {
    val color = when {
        internetConnected && serverConnected -> Color(0xFF4ADE80)
        internetConnected || serverConnected -> Color(0xFFFFA94D)
        else -> Color(0xFF6B7280)
    }
    Box(
        modifier = Modifier
            .size(7.dp)
            .background(color = color, shape = CircleShape)
    )
}

/**
 * 大号天气：图标 + 温度（与时间同字号）+ 描述。
 *
 * 温度是主体，所以按 30sp 排；描述降为 12sp 跟在温度后面，
 * 既不抢视觉重心，也不用挤到下一行。
 */
@Composable
private fun BigWeather(weatherState: WeatherState) {
    val context = LocalContext.current

    val weather = when (weatherState) {
        is WeatherState.Success -> weatherState.weather
        is WeatherState.Error -> weatherState.cachedWeather
        else -> null
    }

    if (weather == null) {
        if (weatherState is WeatherState.Loading) {
            Text(
                text = "天气获取中…",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.4f)
            )
        }
        return
    }

    val iconRes = WeatherIconUtils.getWeatherIconResource(
        context,
        weather.getIconResourceName()
    ).takeIf { it != 0 } ?: R.drawable.weather_cloudy

    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = weather.description,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(26.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = weather.temperature,
            fontSize = 30.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Light,
            color = Color.White.copy(alpha = 0.95f),
            maxLines = 1
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = weather.description,
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.55f),
            maxLines = 1
        )
    }
}
