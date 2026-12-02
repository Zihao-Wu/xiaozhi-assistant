package com.lumi.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.assistant.model.Message
import com.lumi.assistant.viewmodel.VoiceAssistantState

/**
 * 与小智对话页。
 *
 * 从"对话测试"升级成日常可用的对话界面：
 * - 文本：输入框回车发送；
 * - 语音：按住麦克风按钮录音，松手即发送（不依赖唤醒词，也不受模型语言限制）；
 * - 连接状态不再钉一条横幅在顶部，而是作为一条系统消息进入对话流，
 *   连上以后它就被后续对话顶上去了，不占版面。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: VoiceAssistantState,
    onSend: (String) -> Unit,
    onVoiceStart: () -> Unit,
    onVoiceStop: () -> Unit,
    onReconnect: () -> Unit,
    onBack: () -> Unit,
    onClear: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // 新消息自动滚到底部
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = { Text("与小智对话") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                }
            },
            actions = {
                if (!state.isConnected) {
                    TextButton(onClick = onReconnect) { Text("重连") }
                }
                if (state.messages.isNotEmpty()) {
                    TextButton(onClick = onClear) { Text("清空") }
                }
            }
        )

        // 未绑定时提示验证码，方便直接在当前页完成绑定
        if (!state.activation.isActivated && !state.activation.code.isNullOrEmpty()) {
            Text(
                text = "设备未绑定，请在 xiaozhi.me 输入验证码：${state.activation.code}",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.messages.isEmpty()) {
                item {
                    Text(
                        text = "说一句话，或者按住麦克风说话，松手就会发送给你小智。",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(state.messages, key = { it.id }) { message ->
                ChatBubble(message)
            }
        }

        // 录音提示条：固定占位（不录音时高度为 0），
        // 避免插入新节点导致下面的输入行被重建、手势被中断。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (state.isRecording) 36.dp else 0.dp)
        ) {
            if (state.isRecording) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(Color(0xFFE5484D), CircleShape)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "正在录音 · 松开发送  ${formatSeconds(state.recordingSeconds)}",
                        fontSize = 13.sp,
                        color = Color(0xFFE5484D)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (state.isConnected) "说点什么…" else "连接中…") },
                maxLines = 3,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (input.isNotBlank()) {
                            onSend(input)
                            input = ""
                        }
                    }
                )
            )
            Spacer(Modifier.width(8.dp))
            if (input.isBlank()) {
                HoldToTalkButton(
                    enabled = state.isConnected,
                    recording = state.isRecording,
                    onStart = onVoiceStart,
                    onStop = onVoiceStop
                )
            } else {
                Button(
                    onClick = {
                        onSend(input)
                        input = ""
                    },
                    modifier = Modifier.height(52.dp)
                ) {
                    Text("发送")
                }
            }
        }
    }
}

/**
 * 按住说话的麦克风按钮。
 *
 * 手势识别器只挂一次（pointerInput(Unit)），回调用 rememberUpdatedState 取最新值：
 * 若把录音状态当作 key，按下瞬间的重组会把手势协程取消，
 * 表现就是"一按就立刻结束"。
 */
@Composable
private fun HoldToTalkButton(
    enabled: Boolean,
    recording: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val start by rememberUpdatedState(onStart)
    val stop by rememberUpdatedState(onStop)
    val connectable by rememberUpdatedState(enabled)

    val background = when {
        recording -> Color(0xFFE5484D)
        enabled -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(background)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        if (connectable) {
                            start()
                            try {
                                awaitRelease()
                            } finally {
                                stop()
                            }
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Filled.Mic,
            contentDescription = "按住说话",
            tint = if (enabled || recording) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable
private fun ChatBubble(message: Message) {
    // 系统消息（已连接 / 已断开）：居中小字，不占气泡版面
    if (message.isSystem) {
        Text(
            text = message.content,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
        )
        return
    }

    val isUser = message.isFromUser
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (isUser) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Text(
                text = message.content,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = if (isUser) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

private fun formatSeconds(seconds: Float): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
