package com.lumi.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lumi.assistant.MainActivity
import com.lumi.assistant.R

/**
 * 麦克风前台服务。
 *
 * Android 9 起后台应用无法打开麦克风，熄屏一段时间后进程退到后台，
 * `AudioRecord` 会在构造阶段就返回 STATE_UNINITIALIZED，表现为"熄屏后彻底唤不醒"。
 * 声明 microphone 类型的前台服务后，系统允许在熄屏/后台继续录音，唤醒词才能常驻监听。
 *
 * 服务本身不做推理，只负责持有前台身份；录音与唤醒仍由 ViewModel / WakeupManager 驱动。
 */
class WakeupForegroundService : Service() {

    companion object {
        private const val TAG = "WakeupForegroundService"
        private const val CHANNEL_ID = "wakeup_listening"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            try {
                val intent = Intent(context, WakeupForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // Android 12+ 后台启动前台服务受限，应用不在前台时会抛异常，忽略即可
                Log.w(TAG, "启动前台服务失败: ${e.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, WakeupForegroundService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "停止前台服务失败: ${e.message}")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        Log.i(TAG, "麦克风前台服务已启动")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 被系统杀掉后自动重建，保证熄屏唤醒不会因为进程回收而失效
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "麦克风前台服务已停止")
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "语音唤醒",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持麦克风唤醒监听，熄屏也能用唤醒词"
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("语音助手正在待命")
            .setContentText("说唤醒词即可唤起，熄屏状态下同样有效")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
