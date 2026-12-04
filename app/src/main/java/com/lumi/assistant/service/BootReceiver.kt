package com.lumi.assistant.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.lumi.assistant.MainActivity

/**
 * 开机自启：开机广播 → 拉起待机界面 + 启动麦克风前台服务。
 *
 * 这台设备是当成桌面终端用的，断电再来电后没人会去点图标，所以必须能自己起来。
 *
 * 几点说明：
 * - 除标准 BOOT_COMPLETED 外，MIUI/HTC 这类 ROM 另发 QUICKBOOT_POWERON（"快速开机"），
 *   不监听的话在 MIUI 上会表现为"开机了但没启动"。
 * - 录音权限在首次启动时申请；如果用户还没授权（装完没打开过），这里仍把界面拉起来，
 *   由 Activity 走正常的权限申请流程。
 * - Android 10+ 限制后台启动 Activity，startActivity 可能被系统丢弃，此时至少前台服务
 *   已经起来（通知栏可点开）；Android 6~9（本机）没有这个限制。
 * - 小米/红米还需在「安全中心 → 自启动管理」里允许本应用自启动，否则系统会拦掉广播。
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"

        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in BOOT_ACTIONS) return

        Log.i(TAG, "收到开机广播: $action，开始自启动")

        // 1) 先把麦克风前台服务拉起来（有录音权限时），保证熄屏后仍可唤醒
        val canRecord = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (canRecord) {
            WakeupForegroundService.start(context)
        } else {
            Log.w(TAG, "录音权限尚未授予，跳过前台服务，改为拉起界面申请权限")
        }

        // 2) 再拉起待机界面
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                }
            )
            Log.i(TAG, "已拉起待机界面")
        } catch (e: Exception) {
            // Android 10+ 后台启动 Activity 被拦时会走到这里，前台服务仍在，用户点通知可打开
            Log.w(TAG, "拉起界面失败（系统限制后台启动），可从前台服务通知进入: ${e.message}")
        }
    }
}
