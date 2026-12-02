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
import androidx.compose.ui.text.style.TextOverflow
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
 * 左上角信息条：时间 + 日期 + 天气，右上角放连接状态与设置入口。
 *
 * 原先时间出现两次——顶部状态栏一个 18sp，画面中央又一个大时钟，
 * 既重复又把角色表情挤到边上。现在统一收敛到这里：
 * 时间降到 32sp 放在左上角，中间整块留给角色。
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
            .padding(start = 22.dp, end = 10.dp, top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        // 左：时间 / 日期 / 天气
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = currentTime,
                fontSize = 32.sp,
                fontWeight = FontWeight.Light,
                color = Color.White,
                maxLines = 1,
                letterSpacing = 1.sp
            )
            Text(
                text = getCurrentDate(),
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            CompactWeatherLine(weatherState)
        }

        // 右：连接状态 + 设置
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 8.dp, top = 8.dp)
            ) {
                StatusDot(active = internetConnected, label = "网络")
                StatusDot(active = serverConnected, label = "服务")
            }
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = "设置",
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier
                    .size(40.dp)
                    .clickable { onNavigateToSettings() }
                    .padding(10.dp)
            )
        }
    }
}

/** 小型连接状态圆点：亮=已连通，暗=断开 */
@Composable
private fun StatusDot(active: Boolean, label: String) {
    Box(
        modifier = Modifier
            .size(7.dp)
            .background(
                color = if (active) Color(0xFF4ADE80) else Color(0xFF6B7280),
                shape = CircleShape
            )
    )
}

/**
 * 一行式天气：图标 + 温度 + 描述。
 *
 * 不用 [WeatherDisplay]：那个是"图标在上、温度在下"的竖排大块，
 * 塞进左上角会把时间挤掉。这里只保留一行紧凑信息。
 */
@Composable
private fun CompactWeatherLine(weatherState: WeatherState) {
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
            tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = weather.temperature,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White.copy(alpha = 0.9f),
            maxLines = 1
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = weather.description,
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.55f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
