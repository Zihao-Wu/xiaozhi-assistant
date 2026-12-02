package com.lumi.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.rememberNavController
import com.lumi.assistant.navigation.LumiNavGraph
import com.lumi.assistant.service.WakeupForegroundService
import com.lumi.assistant.ui.theme.LumiassistantTheme
import com.lumi.assistant.viewmodel.VoiceAssistantViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
    }

    private var allPermissionsGranted = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // KeyguardLock 必须长期持有：KeyguardLock 释放（被 GC）后锁屏会立刻恢复，
    // 之前用局部变量导致"解锁 3 秒后又锁上"。只在屏幕熄灭时解除禁用。
    @Suppress("DEPRECATION")
    private var keyguardLock: KeyguardManager.KeyguardLock? = null

    private val screenOffReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
            if (intent?.action != android.content.Intent.ACTION_SCREEN_OFF) return
            restoreKeyguard()
        }
    }

    private val requestMultiplePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        Log.d(TAG, "Permission request result: $permissions")
        // 通知权限只影响前台服务通知的可见性，不参与核心功能判定
        allPermissionsGranted = permissions
            .filterKeys { it != Manifest.permission.POST_NOTIFICATIONS }
            .values.all { it }

        if (allPermissionsGranted) {
            Log.i(TAG, "All permissions granted successfully")
            Toast.makeText(this, "权限已授予", Toast.LENGTH_SHORT).show()
            ensureForegroundService()
        } else {
            val deniedPermissions = permissions.filter { !it.value }.keys
            val grantedPermissions = permissions.filter { it.value }.keys
            Log.w(TAG, "Some permissions denied - Denied: $deniedPermissions, Granted: $grantedPermissions")

            // 根据拒绝的权限类型提供不同的提示
            val message = when {
                deniedPermissions.any { it.contains("LOCATION") } ->
                    "需要位置权限才能获取天气信息；录音和电话状态权限用于语音唤醒功能"
                else ->
                    "需要录音和电话状态权限才能使用语音唤醒功能"
            }

            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Log.d(TAG, "MainActivity onCreate started")
        super.onCreate(savedInstanceState)

        // 保持屏幕常亮；熄屏后被唤醒词唤醒时要能直接点亮、显示在本 Activity 上，
        // 并解除非安全锁屏（滑动锁）。FLAG_DISMISS_KEYGUARD 在 Android 6 上是解除滑动锁的
        // 唯一途径（requestDismissKeyguard 从 API 26 才有）。
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )

        // 熄屏唤醒依赖麦克风前台服务：只有应用可见时才能启动（Android 12+ 限制）
        ensureForegroundService()

        // 屏幕熄灭时恢复锁屏策略（见 restoreKeyguard）
        runCatching {
            registerReceiver(
                screenOffReceiver,
                android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF)
            )
        }

        // 启用边到边 + 真正全屏（隐藏状态栏与导航栏）
        enableEdgeToEdge()
        applyImmersiveFullscreen()

        setContent {
            LumiassistantTheme {
                val navController = rememberNavController()
                val viewModel: VoiceAssistantViewModel = hiltViewModel()
                val state by viewModel.state.collectAsState()

                // 权限授予后初始化唤醒SDK
                LaunchedEffect(allPermissionsGranted, state.wakeupStatus) {
                    if (allPermissionsGranted && state.wakeupStatus == "未初始化") {
                        Log.i(TAG, "Initializing wakeup SDK...")
                        viewModel.initWakeup()
                    }
                }

                // 熄屏状态下被唤醒词唤醒时点亮屏幕并解除滑动锁，否则用户说完话看到的还是锁屏
                LaunchedEffect(state.isWakeupTriggered) {
                    if (state.isWakeupTriggered) {
                        handleWakeupOnScreen()
                    }
                }

                // 不使用 Scaffold 的 padding,让内容完全填充屏幕
                Scaffold(modifier = Modifier.fillMaxSize()) { _ ->
                    LumiNavGraph(
                        navController = navController,
                        viewModel = viewModel,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // 请求必要权限
        Log.d(TAG, "About to request permissions")
        requestPermissions()
        Log.d(TAG, "MainActivity onCreate completed")
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        super.onDestroy()
    }

    /**
     * 窗口重新拿到焦点时再次隐藏系统栏。
     *
     * 只设一次是不够的：弹权限框、切后台、系统弹窗之后状态栏会自己回来，
     * 顶部的 status bar 区域就会露出来（用户看到的是"上面还有一块空"）。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    /**
     * 沉浸式全屏：隐藏状态栏 + 导航栏，并允许用户从边缘滑动临时呼出。
     *
     * 两条路径都设：WindowInsetsController（API 30+ 生效）与 systemUiVisibility
     * （Android 6~10 生效，且 IMMERSIVE_STICKY 才能在切回前台后自动保持隐藏）。
     */
    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)

        WindowCompat.getInsetsController(window, window.decorView)?.apply {
            hide(WindowInsetsCompat.Type.statusBars())
            hide(WindowInsetsCompat.Type.navigationBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }

    /**
     * 确保麦克风前台服务在跑。有前台服务身份后，熄屏/后台也能打开麦克风做唤醒监听，
     * 否则系统会让 AudioRecord 直接初始化失败（表现为熄屏后彻底唤不醒）。
     */
    private fun ensureForegroundService() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            WakeupForegroundService.start(this)
        } else {
            Log.w(TAG, "录音权限未授予，暂不启动麦克风前台服务")
        }
    }

    /**
     * 熄屏被唤醒后的处理：点亮屏幕 → 带回前台 → 解除滑动锁。
     *
     * 三步之间有先后依赖（屏幕没亮时解锁无效，Activity 没回前台时 flag 不生效），
     * 所以解锁放在延迟里执行。
     */
    private fun handleWakeupOnScreen() {
        turnScreenOn()
        bringSelfToFront()
        mainHandler.postDelayed({ dismissKeyguard() }, 600L)
    }

    /**
     * 解除锁屏。设备没有设置密码/图案时解除滑动锁；设置了安全锁屏则无法自动解锁，
     * 这种情况下只点亮屏幕并显示在锁屏之上，由用户自己解锁。
     */
    @Suppress("DEPRECATION")
    private fun dismissKeyguard() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        if (!km.isKeyguardLocked) return
        if (km.isKeyguardSecure) {
            Log.w(TAG, "设备已设置安全锁屏，无法自动解锁，仅显示在锁屏之上")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            km.requestDismissKeyguard(this, null)
            Log.i(TAG, "🔓 请求解除锁屏（API 26+ requestDismissKeyguard）")
            return
        }
        // Android 6/7：FLAG_DISMISS_KEYGUARD 在 MIUI 等 ROM 上会被忽略（实测无效），
        // 必须用 KeyguardLock。锁在屏幕熄灭时再恢复，这样唤醒后到下次熄屏之间不会重新上锁。
        try {
            keyguardLock?.reenableKeyguard()
            val lock = km.newKeyguardLock("lumi:wakeup")
            lock.disableKeyguard()
            keyguardLock = lock
            Log.i(TAG, "🔓 已调用 disableKeyguard() 解除滑动锁")
        } catch (e: Exception) {
            Log.e(TAG, "解除锁屏失败", e)
        }
    }

    /** 恢复锁屏策略（屏幕熄灭时调用），避免设备从此永远不锁屏 */
    @Suppress("DEPRECATION")
    private fun restoreKeyguard() {
        runCatching {
            keyguardLock?.reenableKeyguard()
            keyguardLock = null
            Log.d(TAG, "🔒 屏幕熄灭，已恢复锁屏策略")
        }
    }

    /**
     * 点亮屏幕。
     *
     * Android 6 上没有 setTurnScreenOn（API 27+），用 ACQUIRE_CAUSES_WAKEUP 的 wakelock
     * 是最通用的做法：短暂持有 5 秒把屏幕点亮，之后由系统的自动熄屏策略接管。
     */
    @Suppress("DEPRECATION")
    private fun turnScreenOn() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (pm.isScreenOn) return
        try {
            val wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "lumi:wakeup-screen-on"
            )
            wakeLock.acquire(5000L)
            Log.i(TAG, "🔆 唤醒词命中，点亮屏幕")
        } catch (e: Exception) {
            Log.e(TAG, "点亮屏幕失败", e)
        }
    }

    /**
     * 唤醒后把自己带回前台。
     *
     * 熄屏期间用户可能切到了别的应用（设置、锁屏等），只点亮屏幕的话
     * 用户看到的还是系统界面，会以为设备没反应。
     * Activity 已在前台时这个调用是幂等的，不会重建。
     */
    private fun bringSelfToFront() {
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            startActivity(intent)
            Log.i(TAG, "🔆 唤醒后将界面带回前台")
        } catch (e: Exception) {
            Log.e(TAG, "带回前台失败", e)
        }
    }

    /**
     * 请求必要权限(录音权限 + 电话状态权限 + 位置权限)
     */
    private fun requestPermissions() {
        val requiredPermissions = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        // Android 13+ 前台服务通知需要该权限，否则通知不显示，部分 ROM 会因此限制后台录音
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requiredPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        Log.d(TAG, "Checking permissions...")
        requiredPermissions.forEach { permission ->
            val granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
            Log.d(TAG, "Permission $permission: ${if (granted) "GRANTED" else "DENIED"}")
        }

        val permissionsToRequest = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (permissionsToRequest.isNotEmpty()) {
            Log.i(TAG, "Requesting missing permissions: $permissionsToRequest")
            requestMultiplePermissionsLauncher.launch(permissionsToRequest.toTypedArray())
        } else {
            Log.i(TAG, "All permissions already granted")
            allPermissionsGranted = true
        }
    }
}
