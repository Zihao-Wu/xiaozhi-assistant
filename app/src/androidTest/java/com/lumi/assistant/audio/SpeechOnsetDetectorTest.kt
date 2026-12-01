package com.lumi.assistant.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * 校验连续对话窗口的人声判定：真人声应触发，各类环境噪声与瞬时冲击不应触发。
 *
 * 信号用合成方式生成，只验证判据（音量/周期性/过零率/持续时长）本身是否有效，
 * 不依赖真机麦克风。
 */
@RunWith(AndroidJUnit4::class)
class SpeechOnsetDetectorTest {

    private val threshold = 900

    /** 与 AudioRecorder.calculateZeroCrossRate 相同的算法，用于构造测试输入 */
    private fun zeroCrossRate(frame: ShortArray): Float {
        var peak = 0
        frame.forEach { val abs = kotlin.math.abs(it.toInt()); if (abs > peak) peak = abs }
        val deadZone = (peak * 0.05f).toInt()
        if (deadZone <= 0) return 0f
        var crossings = 0
        var lastSign = 0
        frame.forEach {
            val v = it.toInt()
            if (v > deadZone) {
                if (lastSign == -1) crossings++
                lastSign = 1
            } else if (v < -deadZone) {
                if (lastSign == 1) crossings++
                lastSign = -1
            }
        }
        return crossings.toFloat() / (frame.size - 1)
    }

    /** 与 AudioRecorder.calculatePeriodicity 相同的算法 */
    private fun periodicity(frame: ShortArray): Float {
        var energy = 0.0
        frame.forEach { val v = it.toDouble(); energy += v * v }
        if (energy <= 1.0) return 0f
        var best = 0.0
        for (lag in 48..200) {
            var sum = 0.0
            for (i in 0 until frame.size - lag) {
                sum += frame[i].toDouble() * frame[i + lag]
            }
            val r = sum / energy
            if (r > best) best = r
        }
        return best.toFloat()
    }

    private fun volume(frame: ShortArray): Int =
        (frame.sumOf { kotlin.math.abs(it.toInt()).toLong() } / frame.size).toInt()

    /** 归一化到指定的平均幅度，模拟真机音量水平 */
    private fun normalize(signal: DoubleArray, target: Int): ShortArray {
        val current = signal.sumOf { kotlin.math.abs(it) } / signal.size.coerceAtLeast(1)
        val gain = target / current.coerceAtLeast(1e-6)
        return ShortArray(signal.size) {
            (signal[it] * gain).coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
    }

    /** 150Hz 浊音脉冲 + 300/1200/2400Hz 共振峰，模拟人声 */
    private fun speech(amp: Double): ShortArray {
        val n = 9600 // 600ms
        val raw = DoubleArray(n) { i ->
            val t = i / 16000.0
            val env = min(1.0, i / 400.0) * min(1.0, (n - i) / 400.0)
            val v = sin(2 * PI * 150 * t) +
                0.8 * sin(2 * PI * 300 * t) +
                0.45 * sin(2 * PI * 1200 * t) +
                0.2 * sin(2 * PI * 2400 * t)
            env * amp * v / 2.4
        }
        return normalize(raw, 1800)
    }

    /** 50Hz 低频轰隆：空调、桌面震动 */
    private fun rumble(): ShortArray =
        normalize(DoubleArray(9600) { sin(2 * PI * 50 * it / 16000.0) * 3000.0 }, 3000)

    /** 宽带噪声：风噪、电流声 */
    private fun noise(seed: Long, amp: Int): ShortArray {
        var state = seed
        val raw = DoubleArray(9600) {
            state = state * 6364136223846793005L + 1442695040888963407L
            ((state shr 33).toInt() / Int.MAX_VALUE.toDouble()) * 3000.0
        }
        return normalize(raw, amp)
    }

    /** 敲击/关门：每帧一次 3ms 尖峰，其余静音 */
    private fun clickTrain(): ShortArray {
        val raw = DoubleArray(9600)
        var start = 0
        while (start + 48 < raw.size) {
            for (i in start until start + 48) {
                raw[i] = if ((i - start) % 2 == 0) 8000.0 else -8000.0
            }
            start += 960
        }
        return normalize(raw, 1200)
    }

    private fun triggered(signal: ShortArray): Boolean {
        val detector = SpeechOnsetDetector()
        var now = 0L
        for (offset in 0 until signal.size - 960 step 960) {
            val frame = signal.copyOfRange(offset, offset + 960)
            now += 60
            if (detector.feed(volume(frame), zeroCrossRate(frame), periodicity(frame), threshold, now)) {
                return true
            }
        }
        return false
    }

    @Test
    fun `人声正常音量可触发`() {
        assertTrue(triggered(speech(1800.0)))
    }

    @Test
    fun `人声大声可触发`() {
        assertTrue(triggered(speech(4000.0)))
    }

    @Test
    fun `低频轰隆不触发`() {
        assertFalse(triggered(rumble()))
    }

    @Test
    fun `宽带噪声不触发`() {
        assertFalse(triggered(noise(7, 1500)))
    }

    @Test
    fun `轻风噪不触发`() {
        assertFalse(triggered(noise(13, 1100)))
    }

    @Test
    fun `敲击关门不触发`() {
        assertFalse(triggered(clickTrain()))
    }

    @Test
    fun `静音不触发`() {
        assertFalse(triggered(ShortArray(9600)))
    }
}
