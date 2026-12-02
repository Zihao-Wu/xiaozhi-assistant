package com.lumi.assistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.theeasiestway.opus.Constants
import com.theeasiestway.opus.Opus
import kotlinx.coroutines.*
import java.util.concurrent.LinkedBlockingQueue

private const val TAG = "AudioPlayer"

class AudioPlayer {
    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHANNELS = 1
        // 60ms frame at 16kHz = 960 samples
        private const val FRAME_SIZE = 960
    }

    private var audioTrack: AudioTrack? = null
    private var opus: Opus? = null
    private val audioQueue = LinkedBlockingQueue<ByteArray>()
    private var playbackJob: Job? = null

    @Volatile
    private var isPlaying = false

    // 最后一次入队时间：用于估算"是否真的还在出声"（见 isSpeakingNow）
    @Volatile
    private var lastEnqueueAt = 0L

    // 已送进 AudioTrack 的采样数，用于媒体卡显示"已播放 mm:ss"。
    // 服务端不告诉我们音频总时长，只能按实际播放的样本数算已播时长。
    @Volatile
    private var playedSamples = 0L

    fun start() {
        if (isPlaying) {
            Log.d(TAG, "Already playing, skip start")
            return
        }

        Log.d(TAG, "Starting AudioPlayer")

        // 初始化 AudioTrack
        initAudioTrack()

        // 初始化 Opus 解码器
        if (!initOpusDecoder()) {
            Log.e(TAG, "Failed to initialize Opus decoder")
            return
        }

        isPlaying = true
        audioTrack?.play()
        Log.d(TAG, "AudioTrack started, state: ${audioTrack?.playState}")

        // 启动播放协程
        playbackJob = CoroutineScope(Dispatchers.IO).launch {
            Log.d(TAG, "Playback coroutine started")

            while (isPlaying) {
                try {
                    val data = audioQueue.poll()
                    if (data != null && data.isNotEmpty()) {
                        decodeAndPlay(data)
                    } else {
                        delay(5)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error in playback loop", e)
                }
            }

            Log.d(TAG, "Playback coroutine ended")
        }
    }

    fun enqueue(opusData: ByteArray) {
        if (opusData.isNotEmpty()) {
            val added = audioQueue.offer(opusData)
            lastEnqueueAt = System.currentTimeMillis()
            Log.d(TAG, "Enqueued ${opusData.size} bytes, success=$added, queueSize=${audioQueue.size}")
        }
    }

    fun stop() {
        Log.d(TAG, "Stopping AudioPlayer")
        isPlaying = false
        playbackJob?.cancel()
        playbackJob = null

        try {
            opus?.decoderRelease()
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing Opus decoder", e)
        }
        opus = null

        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping AudioTrack", e)
        }
        audioTrack = null

        audioQueue.clear()
        Log.d(TAG, "AudioPlayer stopped")
    }

    fun clear() {
        audioQueue.clear()
    }

    private fun initOpusDecoder(): Boolean {
        return try {
            opus = Opus()

            // 初始化解码器: 16kHz, 单声道
            val result = opus?.decoderInit(Constants.SampleRate._16000(), Constants.Channels.mono())

            // Opus 成功返回 0，失败返回负数
            if (result != null && result >= 0) {
                Log.d(TAG, "Opus decoder initialized: sampleRate=$SAMPLE_RATE, channels=mono, frameSize=$FRAME_SIZE, result=$result")
                true
            } else {
                Log.e(TAG, "Opus decoder init failed with result: $result")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to init Opus decoder", e)
            false
        }
    }

    private fun initAudioTrack() {
        val bufferSize = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        Log.d(TAG, "AudioTrack initialized: sampleRate=$SAMPLE_RATE, bufferSize=$bufferSize")
    }

    private fun decodeAndPlay(opusData: ByteArray) {
        val decoder = opus ?: return

        try {
            // 使用 JNI Opus 解码：输入 ByteArray，输出 ByteArray（PCM 格式）
            // 60ms @ 16kHz = 960 samples
            val pcmBytes = decoder.decode(opusData, Constants.FrameSize._960())

            if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                // 写入 AudioTrack
                val written = audioTrack?.write(pcmBytes, 0, pcmBytes.size) ?: -1
                if (written > 0) {
                    // 16bit 单声道：每样本 2 字节
                    playedSamples += written / 2
                }
                Log.d(TAG, "Decoded ${opusData.size}B Opus -> ${pcmBytes.size}B PCM, written: $written")

                if (written < 0) {
                    Log.e(TAG, "AudioTrack write error: $written")
                }
            } else {
                Log.w(TAG, "Decoder returned null or empty for ${opusData.size} bytes")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error decoding Opus", e)
        }
    }

    fun isPlaying(): Boolean = isPlaying

    /** 本轮已播放时长（毫秒），按实际写进 AudioTrack 的样本数折算 */
    fun playedMs(): Long = playedSamples * 1000L / SAMPLE_RATE

    /** 新一轮播报开始时清零播放进度 */
    fun resetPlayedProgress() {
        playedSamples = 0L
    }

    /**
     * 是否正在出声（扬声器有声音）。
     *
     * [isPlaying] 只是"播放器已启动"的标志，连接成功后一直为 true，不能用它判断播报状态。
     * 这里按队列剩余块数估算：服务端每块 60ms，再留 200ms 尾音。
     * 连续对话判定必须用它——AI 播报期间若把扬声器声音当作用户开口，
     * 会形成"播放→被听到→续接录音→又回答→再播放"的死循环。
     */
    fun isSpeakingNow(): Boolean {
        if (!isPlaying) return false
        if (audioQueue.isNotEmpty()) return true
        // 600ms 而不是 200ms：AudioTrack 写入后还有缓冲延迟，
        // 尾音判定太短会让麦克风把扬声器余音当成用户开口（自激）。
        val remainMs = 600L
        return System.currentTimeMillis() - lastEnqueueAt < remainMs
    }
}
