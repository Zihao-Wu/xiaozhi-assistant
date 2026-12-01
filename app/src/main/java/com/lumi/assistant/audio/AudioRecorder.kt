package com.lumi.assistant.audio

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.theeasiestway.opus.Constants
import com.theeasiestway.opus.Opus
import kotlinx.coroutines.*

private const val TAG = "AudioRecorder"

class AudioRecorder(
    private val onAudioData: (ByteArray) -> Unit,
    private val onRecordingTime: (Float) -> Unit,
    private val onVolumeUpdate: ((Int) -> Unit)? = null,
    private val onFrameAnalyzed: ((volume: Int, zeroCrossRate: Float, periodicity: Float) -> Unit)? = null
) {
    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHANNELS = 1
        // 60ms @ 16kHz = 960 samples
        private const val FRAME_SIZE = 960

        // 周期性搜索范围：lag 48~200 采样，对应基频 80~333Hz（覆盖男女声主要基频区间）
        private const val PERIOD_MIN_LAG = 48
        private const val PERIOD_MAX_LAG = 200
    }

    private var audioRecord: AudioRecord? = null
    private var opusEncoder: Opus? = null
    private var recordingJob: Job? = null
    private var isRecording = false
    private var startTime = 0L

    fun start(context: android.content.Context): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "录音权限未授予")
            return false
        }
        if (isRecording) {
            Log.w(TAG, "已在录音中，忽略重复启动")
            return true
        }
        // 清掉上一次可能残留的句柄，避免麦克风被自己长期占用
        releaseRecord()

        // 初始化 Opus 编码器
        if (!initOpusEncoder()) {
            Log.e(TAG, "Opus 编码器初始化失败")
            return false
        }

        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SIZE * 2)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord 创建失败", e)
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            // 必须释放：未初始化的 AudioRecord 也可能占着麦克风，导致唤醒引擎永久拿不到
            Log.e(TAG, "AudioRecord 初始化失败，释放麦克风句柄")
            runCatching { record.release() }
            return false
        }

        audioRecord = record
        isRecording = true
        startTime = System.currentTimeMillis()
        record.startRecording()
        Log.d(TAG, "开始录音: sampleRate=$SAMPLE_RATE, frameSize=$FRAME_SIZE")

        recordingJob = CoroutineScope(Dispatchers.IO).launch {
            val buffer = ShortArray(FRAME_SIZE)

            while (isRecording) {
                val read = audioRecord?.read(buffer, 0, FRAME_SIZE) ?: 0
                if (read > 0) {
                    // 使用 JNI Opus 编码器编码 PCM → Opus
                    encodeOpus(buffer, read)
                }

                val elapsed = (System.currentTimeMillis() - startTime) / 1000f
                withContext(Dispatchers.Main) {
                    onRecordingTime(elapsed)
                }
            }
        }

        return true
    }

    /** 释放 AudioRecord 句柄（幂等，重复调用安全） */
    private fun releaseRecord() {
        audioRecord?.let { rec ->
            runCatching { if (isRecording) rec.stop() }
            runCatching { rec.release() }
        }
        audioRecord = null
    }

    fun stop() {
        Log.d(TAG, "停止录音")
        val wasRecording = isRecording
        isRecording = false
        if (wasRecording) {
            recordingJob?.cancel()
        }
        recordingJob = null

        releaseRecord()

        try {
            opusEncoder?.encoderRelease()
        } catch (e: Exception) {
            Log.e(TAG, "释放 Opus 编码器失败", e)
        }
        opusEncoder = null
    }

    private fun initOpusEncoder(): Boolean {
        return try {
            opusEncoder = Opus()

            // 初始化编码器: 16kHz, 单声道
            val result = opusEncoder?.encoderInit(
                Constants.SampleRate._16000(),
                Constants.Channels.mono(),
                Constants.Application.audio()
            )

            if (result != null && result >= 0) {
                // 设置比特率（可选，自动模式）
                opusEncoder?.encoderSetBitrate(Constants.Bitrate.auto())

                Log.d(TAG, "Opus 编码器初始化成功: sampleRate=$SAMPLE_RATE, channels=mono, result=$result")
                true
            } else {
                Log.e(TAG, "Opus 编码器初始化失败: result=$result")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Opus 编码器初始化异常", e)
            false
        }
    }

    private fun encodeOpus(pcmBuffer: ShortArray, size: Int) {
        val encoder = opusEncoder ?: return

        try {
            // 计算音量、过零率与周期性，供连续对话窗口判断是否为真人开口
            val volume = calculateVolume(pcmBuffer, size)
            val zeroCrossRate = calculateZeroCrossRate(pcmBuffer, size)
            val periodicity = calculatePeriodicity(pcmBuffer, size)
            CoroutineScope(Dispatchers.Main).launch {
                onVolumeUpdate?.invoke(volume)
                onFrameAnalyzed?.invoke(volume, zeroCrossRate, periodicity)
            }

            // 将 ShortArray 转换为 ByteArray (Little-Endian)
            val pcmBytes = ByteArray(size * 2)
            for (i in 0 until size) {
                val sample = pcmBuffer[i].toInt()
                pcmBytes[i * 2] = (sample and 0xFF).toByte()           // 低字节
                pcmBytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte() // 高字节
            }

            // 使用 JNI Opus 编码: ByteArray PCM → ByteArray Opus
            val opusData = encoder.encode(pcmBytes, Constants.FrameSize._960())

            if (opusData != null && opusData.isNotEmpty()) {
                onAudioData(opusData)
                Log.d(TAG, "编码成功: ${pcmBytes.size}B PCM -> ${opusData.size}B Opus")
            } else {
                Log.w(TAG, "编码返回空数据")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Opus 编码失败", e)
        }
    }

    /**
     * 计算音频音量（RMS）
     */
    private fun calculateVolume(buffer: ShortArray, size: Int): Int {
        var sum = 0L
        for (i in 0 until size) {
            sum += kotlin.math.abs(buffer[i].toInt())
        }
        val volume = if (size > 0) (sum / size).toInt() else 0
        // 只在音量变化较大时输出日志，避免刷屏
        if (volume > 500) {
            Log.d(TAG, "检测到声音: 音量=$volume")
        }
        return volume
    }

    /**
     * 计算过零率（0..1）：带死区的符号翻转比例。
     *
     * 死区取本帧峰值的 5%，用于忽略底噪引起的抖动，
     * 让结果真实反映信号主频高低：
     * - 人声（含浊音基频与共振峰）：约 0.02~0.45
     * - 低频轰隆（空调/桌面震动）：< 0.02
     * - 宽带噪声（电流声/风噪）：> 0.45
     */
    private fun calculateZeroCrossRate(buffer: ShortArray, size: Int): Float {
        if (size <= 1) return 0f

        var peak = 0
        for (i in 0 until size) {
            val abs = kotlin.math.abs(buffer[i].toInt())
            if (abs > peak) peak = abs
        }
        val deadZone = (peak * 0.05f).toInt()
        if (deadZone <= 0) return 0f

        var crossings = 0
        var lastSign = 0
        for (i in 0 until size) {
            val value = buffer[i].toInt()
            if (value > deadZone) {
                if (lastSign == -1) crossings++
                lastSign = 1
            } else if (value < -deadZone) {
                if (lastSign == 1) crossings++
                lastSign = -1
            }
        }
        return crossings.toFloat() / (size - 1)
    }

    /**
     * 计算周期性：80~333Hz 范围内归一化自相关的峰值（0..1）。
     *
     * 这是区分"人声"与"环境噪声"最有效的特征：
     * - 人声浊音段（含元音、响辅音）自相关峰值很高，实测 0.4~0.9；
     * - 风噪、电流声、键盘声几乎没有周期性，峰值通常在 0.1 以下；
     * - 50Hz 低频轰隆的周期约 320 采样，超出搜索范围，因此不会被误判为周期性。
     */
    private fun calculatePeriodicity(buffer: ShortArray, size: Int): Float {
        if (size <= PERIOD_MAX_LAG + 1) return 0f

        var energy = 0.0
        for (i in 0 until size) {
            val v = buffer[i].toDouble()
            energy += v * v
        }
        if (energy <= 1.0) return 0f

        var best = 0.0
        for (lag in PERIOD_MIN_LAG..PERIOD_MAX_LAG) {
            val count = size - lag
            var sum = 0.0
            var i = 0
            while (i < count) {
                sum += buffer[i].toDouble() * buffer[i + lag]
                i++
            }
            val r = sum / energy
            if (r > best) best = r
        }
        return best.toFloat()
    }

    fun isRecording(): Boolean = isRecording


}
