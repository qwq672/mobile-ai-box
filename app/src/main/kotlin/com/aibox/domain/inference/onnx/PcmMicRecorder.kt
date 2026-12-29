package com.aibox.domain.inference.onnx

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 简单可靠的 PCM16 单声道麦克风采集（默认 16kHz，硬件不支持 16k 时回退 48k 并线性重采样到 16k）。
 * 供 VAD 测试与未来语音 ASR/电话前端共用。调用前必须确保 RECORD_AUDIO 运行时权限已授予。
 */
object PcmMicRecorder {

    data class Recorded(val samples16k: FloatArray, val hardwareSampleRate: Int, val actualSeconds: Float)

    @SuppressLint("MissingPermission")
    suspend fun recordFixed(context: Context, durationMs: Int, onProgress: (Float) -> Unit = {}): Recorded =
        withContext(Dispatchers.IO) {
            val candidates = intArrayOf(16000, 48000, 44100)
            var chosenRate = 0
            var minBuf = 0
            for (r in candidates) {
                val m = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (m > 0) { chosenRate = r; minBuf = m; break }
            }
            if (chosenRate <= 0) throw IllegalStateException("设备不支持可用的麦克风采样率")

            val hwBufSize = maxOf(minBuf * 2, chosenRate / 5)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                chosenRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                hwBufSize
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder.release() }
                throw IllegalStateException("AudioRecord 初始化失败（请检查麦克风权限或被占用情况）")
            }

            val totalTarget = (chosenRate.toLong() * durationMs / 1000L).toInt()
            val raw = ArrayList<Short>(totalTarget)
            val chunk = ShortArray(1024)
            try {
                recorder.startRecording()
                while (raw.size < totalTarget) {
                    val want = minOf(chunk.size, totalTarget - raw.size)
                    val n = recorder.read(chunk, 0, want)
                    if (n > 0) {
                        for (i in 0 until n) raw.add(chunk[i])
                        onProgress((raw.size.toFloat() / totalTarget).coerceIn(0f, 1f))
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }

            val shorts = ShortArray(raw.size) { raw[it] }
            val floats = FloatArray(shorts.size) { shorts[it] / 32768.0f }
            val out = if (chosenRate == 16000) floats else resampleLinear(floats, chosenRate, 16000)
            Recorded(out, chosenRate, out.size.toFloat() / 16000f)
        }

    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || dstRate <= 0) return FloatArray(0)
        val outLen = (input.size.toLong() * dstRate / srcRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val ratio = srcRate.toDouble() / dstRate
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, input.size - 1)
            val next = (idx + 1).coerceAtMost(input.size - 1)
            val frac = (pos - idx).toFloat()
            out[i] = input[idx] * (1f - frac) + input[next] * frac
        }
        return out
    }
}
