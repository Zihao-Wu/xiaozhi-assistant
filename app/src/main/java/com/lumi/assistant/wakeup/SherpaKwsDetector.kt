package com.lumi.assistant.wakeup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 中文关键词唤醒检测器（sherpa-onnx KWS / Zipformer transducer）。
 *
 * 换成这套引擎的原因：openWakeWord 是"一个唤醒词一个模型"，官方只提供英文预训练模型，
 * 中文词必须自己训练；而 sherpa-onnx 的 KWS 本质是一个 3.3M 参数的小型流式识别模型，
 * 解码时只允许输出你给的关键词，所以**换唤醒词只是改一行拼音文本**，不需要训练。
 *
 * 关键词格式（见 assets/kws/keywords.txt）：
 *   n ǐ h ǎo x iǎo zh ì @你好小智
 * 即"声母 + 带调韵母"的 token 序列，加上 @中文 作为回显名。
 *
 * 采样：16kHz 单声道 int16，每 100ms 送一帧；FloatArray 需归一化到 [-1,1]（与 openWakeWord
 * 要求保留 int16 数值范围**不同**，这点极易搞混）。
 */
class SherpaKwsDetector(private val context: Context) {

    companion object {
        private const val TAG = "WakeWord-KWS"

        /** 每次送入模型的采样数：100ms @16kHz */
        private const val CHUNK_SAMPLES = 1600
    }

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var spotter: KeywordSpotter? = null
    private var keywordsText: String = ""

    /** 触发阈值（0~1），值越小越灵敏；重建 spotter 后生效 */
    @Volatile var threshold: Float = WakeupConfig.KEYWORDS_THRESHOLD

    /**
     * 启动检测。
     *
     * @param keywords 关键词文本（每行一条）。空串表示沿用 assets 里的 keywords.txt。
     * @param onDetected 命中回调，参数为命中的显示名（@ 后面的中文）
     * @return 是否真正启动成功。麦克风被占用时返回 false，调用方需要延迟重试。
     */
    fun start(
        keywords: String,
        onDetected: (String) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (running.get()) {
            Log.w(TAG, "已在运行，忽略重复启动")
            return true
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onError("缺少录音权限")
            return false
        }

        keywordsText = keywords
        try {
            loadSpotter()
        } catch (e: Throwable) {
            Log.e(TAG, "模型加载失败", e)
            onError("唤醒模型加载失败: ${e.message}")
            release()
            return false
        }

        val minBuf = AudioRecord.getMinBufferSize(
            WakeupConfig.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, CHUNK_SAMPLES * 8)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                WakeupConfig.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord 创建失败", e)
            onError("麦克风初始化失败: ${e.message}")
            release()
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            onError("麦克风不可用（可能被其他应用占用）")
            record.release()
            release()
            return false
        }

        audioRecord = record
        running.set(true)
        thread = Thread({ loop(record, onDetected) }, "kws-detect").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
        Log.i(TAG, "唤醒检测已启动, threshold=$threshold, keywords=${keywords.ifBlank { "assets/kws/keywords.txt" }}")
        return true
    }

    private fun loadSpotter() {
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = WakeupConfig.SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = WakeupConfig.ENCODER_MODEL,
                    decoder = WakeupConfig.DECODER_MODEL,
                    joiner = WakeupConfig.JOINER_MODEL
                ),
                tokens = WakeupConfig.TOKENS_FILE,
                numThreads = 1,
                modelType = "zipformer2"
            ),
            keywordsFile = WakeupConfig.KEYWORDS_FILE,
            // 关键词加分：越大越容易在 beam search 里被选中
            keywordsScore = 1.5f,
            // 触发阈值：越小越灵敏；0.25 是官方示例的默认值
            keywordsThreshold = threshold
        )
        spotter = KeywordSpotter(context.assets, config).also {
            Log.i(TAG, "KWS 模型已加载 (encoder=${WakeupConfig.ENCODER_MODEL})")
        }
    }

    private fun loop(record: AudioRecord, onDetected: (String) -> Unit) {
        val spotter = this.spotter ?: return
        val stream = spotter.createStream(keywordsText)

        val buf = ShortArray(CHUNK_SAMPLES)
        val flt = FloatArray(CHUNK_SAMPLES)

        var lastDetectAt = 0L
        var lastLogAt = 0L
        var peak = 0

        record.startRecording()
        Log.i(TAG, "开始采集 (${WakeupConfig.SAMPLE_RATE}Hz mono)")

        try {
            while (running.get()) {
                val n = record.read(buf, 0, CHUNK_SAMPLES)
                if (n != CHUNK_SAMPLES) {
                    if (n < 0) Log.w(TAG, "read 返回错误码 $n")
                    continue
                }

                // sherpa 要求归一化到 [-1, 1]
                for (i in 0 until CHUNK_SAMPLES) {
                    val v = buf[i].toInt()
                    flt[i] = v / 32768.0f
                    val a = if (v < 0) -v else v
                    if (a > peak) peak = a
                }

                stream.acceptWaveform(flt, WakeupConfig.SAMPLE_RATE)
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                }

                val result = spotter.getResult(stream)
                val keyword = result.keyword

                val now = System.currentTimeMillis()
                if (now - lastLogAt > 5000) {
                    Log.d(TAG, "listening... pcmPeak=$peak")
                    peak = 0
                    lastLogAt = now
                }

                if (keyword.isNotEmpty()) {
                    // 命中后必须 reset，否则同一段音频会持续报同一个词
                    spotter.reset(stream)
                    if (now - lastDetectAt >= WakeupConfig.DETECTION_COOLDOWN_MS) {
                        lastDetectAt = now
                        Log.i(TAG, "唤醒命中: $keyword")
                        onDetected(keyword)
                    }
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "检测循环异常", e)
        } finally {
            runCatching { stream.release() }
            runCatching { record.stop() }
            Log.i(TAG, "采集已停止")
        }
    }

    fun stop() {
        running.set(false)
        runCatching { audioRecord?.stop() }
        thread?.let { t -> runCatching { t.join(800) } }
        thread = null
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    fun release() {
        stop()
        runCatching { spotter?.release() }
        spotter = null
    }
}
