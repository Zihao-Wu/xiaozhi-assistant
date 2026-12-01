package com.lumi.assistant.wakeup

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * openwakeword 本地唤醒检测器（直接调用 onnxruntime-android）。
 *
 * 为什么不用第三方库 `xyz.rementia:openwakeword`：
 * 该库在 AudioRecorder 里把 PCM 除以 32768 归一化到 [-1, 1] 再喂给
 * melspectrogram.onnx，而 openwakeword 的 mel 模型要求输入保持 int16 数值范围
 * （-32768~32767）。幅度被缩小 32768 倍后 log-mel 特征整体偏移，导致任何模型
 * 输出都恒定在 0.0008 左右，唤醒永远不会命中（实测两个内置模型均如此）。
 *
 * 本实现完全对齐官方 Python 流程：
 *   pcm(int16) -> mel(input=[1,1280]) -> 缓存 76 帧
 *             -> embedding(input_1=[1,76,32,1]) -> 缓存 16 帧 x 96 维
 *             -> 分类模型([1,16,96]) -> 置信度
 */
class OpenWakeWordDetector(private val context: Context) {

    companion object {
        private const val TAG = "WakeWord-OWW"

        /** 每次送入 mel 模型的采样数（80ms @16kHz），与引擎帧长一致 */
        private const val CHUNK_SAMPLES = 1280

        /** mel 模型要求的最小输入样本数 */
        private const val MEL_MAX_FRAMES = 76
        private const val EMBEDDING_DIM = 96
        private const val FEATURE_FRAMES = 16
        private const val MEL_BINS = 32

        /** 连续多少帧超过阈值才算命中（防止单帧噪声误触发） */
        private const val REQUIRED_HITS = 2
    }

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var audioRecord: AudioRecord? = null

    private var env: OrtEnvironment? = null
    private var melSession: OrtSession? = null
    private var embSession: OrtSession? = null
    private var clsSession: OrtSession? = null
    private var clsInputName: String = ""
    private var melInputName: String = "input"
    private var embInputName: String = "input_1"

    @Volatile var threshold: Float = WakeupConfig.WAKE_WORD_THRESHOLD

    /** 当前生效的模型文件名，供日志/界面展示 */
    @Volatile var modelFile: String = WakeupConfig.WAKE_WORD_MODEL
        private set

    /**
     * 启动检测。
     * @param onScore 每帧置信度回调（用于界面/日志观测灵敏度）
     * @param onDetected 命中回调，参数为置信度
     * @return 是否真正启动成功。麦克风被占用时会返回 false，调用方应重试。
     */
    fun start(
        modelFile: String,
        onScore: ((Float) -> Unit)? = null,
        onDetected: (Float) -> Unit,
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

        this.modelFile = modelFile
        try {
            loadModels(modelFile)
        } catch (e: Exception) {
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

        thread = Thread({ loop(record, onScore, onDetected) }, "oww-detect").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
        Log.i(TAG, "唤醒检测已启动: model=$modelFile, threshold=$threshold")
        return true
    }

    private fun loadModels(modelFile: String) {
        val e = OrtEnvironment.getEnvironment()
        env = e
        val opts = OrtSession.SessionOptions().apply {
            // 单线程足够：每 80ms 只有一次小推理，避免和老设备争抢 CPU
            setIntraOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

        melSession = e.createSession(readAsset(WakeupConfig.MEL_SPECTROGRAM_MODEL), opts)
        embSession = e.createSession(readAsset(WakeupConfig.EMBEDDING_MODEL), opts)
        val cls = e.createSession(readAsset(modelFile), opts)
        clsSession = cls
        clsInputName = cls.inputNames.first()
        melInputName = melSession!!.inputNames.first()
        embInputName = embSession!!.inputNames.first()

        Log.i(
            TAG,
            "模型已加载: mel=$melInputName emb=$embInputName cls=$clsInputName, " +
                "warmup=${warmup()}ms"
        )
    }

    /** 预热：让 ORT 完成图优化与内存分配，避免首帧耗时抖动 */
    private fun warmup(): Long {
        val t0 = System.currentTimeMillis()
        runCatching {
            val zero = FloatArray(CHUNK_SAMPLES)
            val mel = inferMel(zero)
            if (mel != null) {
                val feats = FloatArray(MEL_MAX_FRAMES * MEL_BINS)
                inferEmbedding(feats)
            }
            inferClass(FloatArray(FEATURE_FRAMES * EMBEDDING_DIM))
        }.onFailure { Log.w(TAG, "预热失败: ${it.message}") }
        return System.currentTimeMillis() - t0
    }

    private fun readAsset(name: String): ByteArray =
        context.assets.open(name).use { it.readBytes() }

    private fun loop(
        record: AudioRecord,
        onScore: ((Float) -> Unit)?,
        onDetected: (Float) -> Unit
    ) {
        val buf = ShortArray(CHUNK_SAMPLES)
        val flt = FloatArray(CHUNK_SAMPLES)

        // mel 帧环形缓存，不足时前置零（与官方 padding 行为一致）
        val melBuf = ArrayDeque<FloatArray>(MEL_MAX_FRAMES)
        repeat(MEL_MAX_FRAMES) { melBuf.addLast(FloatArray(MEL_BINS)) }

        // embedding 帧缓存
        val featBuf = ArrayDeque<FloatArray>(FEATURE_FRAMES)

        var hits = 0
        var lastDetectAt = 0L
        var lastScoreLogAt = 0L
        var peak = 0f
        var pcmPeak = 0
        var melPeak = 0f

        record.startRecording()
        Log.i(TAG, "开始采集 (${WakeupConfig.SAMPLE_RATE}Hz mono)")

        try {
            while (running.get()) {
                val n = record.read(buf, 0, CHUNK_SAMPLES)
                if (n != CHUNK_SAMPLES) {
                    if (n < 0) Log.w(TAG, "read 返回错误码 $n")
                    continue
                }
                // 关键：保持 int16 数值范围，不做 /32768 归一化
                for (i in 0 until CHUNK_SAMPLES) {
                    val v = buf[i].toInt()
                    flt[i] = v.toFloat()
                    val a = if (v < 0) -v else v
                    if (a > pcmPeak) pcmPeak = a
                }

                val mel = inferMel(flt) ?: continue
                for (row in mel) {
                    melBuf.addLast(row)
                    while (melBuf.size > MEL_MAX_FRAMES) melBuf.removeFirst()
                    for (v in row) if (v > melPeak) melPeak = v
                }

                val flat = FloatArray(MEL_MAX_FRAMES * MEL_BINS)
                var k = 0
                for (row in melBuf) {
                    System.arraycopy(row, 0, flat, k, MEL_BINS)
                    k += MEL_BINS
                }
                val emb = inferEmbedding(flat) ?: continue
                featBuf.addLast(emb)
                while (featBuf.size > FEATURE_FRAMES) featBuf.removeFirst()

                // 不足 16 帧时用零填充，保证分类模型输入恒定
                val featFlat = FloatArray(FEATURE_FRAMES * EMBEDDING_DIM)
                val offset = (FEATURE_FRAMES - featBuf.size) * EMBEDDING_DIM
                var idx = offset
                for (row in featBuf) {
                    System.arraycopy(row, 0, featFlat, idx, EMBEDDING_DIM)
                    idx += EMBEDDING_DIM
                }

                val score = inferClass(featFlat) ?: continue
                onScore?.invoke(score)
                if (score > peak) peak = score

                val now = System.currentTimeMillis()
                // 每 2 秒打一次峰值，方便现场判断灵敏度是否足够
                if (now - lastScoreLogAt > 2000) {
                    Log.d(
                        TAG,
                        "score peak=${"%.3f".format(peak)} current=${"%.3f".format(score)} " +
                            "pcmPeak=$pcmPeak melPeak=${"%.2f".format(melPeak)}"
                    )
                    peak = 0f
                    pcmPeak = 0
                    melPeak = 0f
                    lastScoreLogAt = now
                }

                if (score >= threshold) {
                    hits++
                    if (hits >= REQUIRED_HITS && now - lastDetectAt > WakeupConfig.DETECTION_COOLDOWN_MS) {
                        lastDetectAt = now
                        hits = 0
                        Log.i(TAG, "唤醒命中: score=${"%.3f".format(score)}")
                        onDetected(score)
                    }
                } else {
                    hits = 0
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "检测循环异常", e)
        } finally {
            runCatching { record.stop() }
            Log.i(TAG, "采集已停止")
        }
    }

    /** mel：输入 [1, CHUNK]，输出 [frames, 32] */
    private fun inferMel(pcm: FloatArray): List<FloatArray>? {
        val e = env ?: return null
        val s = melSession ?: return null
        OnnxTensor.createTensor(
            e, FloatBuffer.wrap(pcm), longArrayOf(1, pcm.size.toLong())
        ).use { input ->
            s.run(mapOf(melInputName to input)).use { result ->
                val t = result[0] as OnnxTensor
                val elements = t.floatBuffer.remaining()
                val frames = elements / MEL_BINS
                if (frames <= 0) return null
                val fb = t.floatBuffer
                val out = ArrayList<FloatArray>(frames)
                val row = FloatArray(MEL_BINS)
                repeat(frames) {
                    fb.get(row)
                    // openwakeword 官方 AudioFeatures._get_melspectrogram 默认
                    // melspec_transform=lambda x: x/10+2；embedding 模型是用变换后的值（约 2~11）
                    // 训练的，直接把原始 log-mel（约 60~100）喂给 embedding 会让分类 score
                    // 恒在 0.00x，唤醒永不触发。
                    // 实测：官方 alexa 测试音频，缺此变换 max=0.0005，补齐后 max=1.0000。
                    for (j in 0 until MEL_BINS) row[j] = row[j] / 10f + 2f
                    out.add(row.copyOf())
                }
                return out
            }
        }
    }

    /** embedding：输入 [1, 76, 32, 1]，输出 96 维 */
    private fun inferEmbedding(melFlat: FloatArray): FloatArray? {
        val e = env ?: return null
        val s = embSession ?: return null
        OnnxTensor.createTensor(
            e, FloatBuffer.wrap(melFlat), longArrayOf(1, MEL_MAX_FRAMES.toLong(), MEL_BINS.toLong(), 1)
        ).use { input ->
            s.run(mapOf(embInputName to input)).use { result ->
                val t = result[0] as OnnxTensor
                val fb = t.floatBuffer
                val out = FloatArray(fb.remaining())
                fb.get(out)
                return if (out.size >= EMBEDDING_DIM) out.copyOf(EMBEDDING_DIM) else out
            }
        }
    }

    /** 分类：输入 [1, 16, 96]，输出标量 */
    private fun inferClass(featFlat: FloatArray): Float? {
        val e = env ?: return null
        val s = clsSession ?: return null
        OnnxTensor.createTensor(
            e, FloatBuffer.wrap(featFlat), longArrayOf(1, FEATURE_FRAMES.toLong(), EMBEDDING_DIM.toLong())
        ).use { input ->
            s.run(mapOf(clsInputName to input)).use { result ->
                val t = result[0] as OnnxTensor
                val fb = t.floatBuffer
                return if (fb.remaining() > 0) fb.get(0) else null
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { audioRecord?.stop() }
        thread?.let { t ->
            runCatching { t.join(800) }
        }
        thread = null
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    fun release() {
        stop()
        runCatching { melSession?.close() }
        runCatching { embSession?.close() }
        runCatching { clsSession?.close() }
        melSession = null
        embSession = null
        clsSession = null
        env = null
    }
}
