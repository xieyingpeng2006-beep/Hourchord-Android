package com.hourchord.android

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val MUSIC_SPECTRUM_BANDS = 12

internal data class MusicAudioFrame(
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val beat: Float = 0f,
    val bands: List<Float> = EmptyBands,
) {
    companion object {
        val EmptyBands: List<Float> = List(MUSIC_SPECTRUM_BANDS) { 0f }
        val Silence = MusicAudioFrame()
        private val frames = MutableStateFlow(Silence)
        val flow = frames.asStateFlow()

        private const val FFT_SIZE = 64
        private val HANN = FloatArray(FFT_SIZE) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / (FFT_SIZE - 1))).toFloat()
        }
        // 12 个对数间隔频带，覆盖 64 点实数 FFT 的 bin 1..31（约 125Hz..4kHz）
        private val BAND_START = intArrayOf(1, 2, 3, 4, 5, 6, 8, 10, 13, 16, 20, 25)
        private val BAND_END = intArrayOf(1, 2, 3, 4, 5, 7, 9, 12, 15, 19, 24, 31)
        // 听觉等响度补偿：低频稳重、中高频人声与泛音更灵敏
        private val BAND_GAIN = floatArrayOf(1.65f, 1.95f, 2.25f, 2.55f, 2.85f, 3.15f, 3.45f, 3.80f, 4.15f, 4.55f, 4.95f, 5.40f)
    }

    /** Reads a downsampled view of the player's PCM. TeeAudioProcessor forwards the original PCM. */
    @OptIn(UnstableApi::class)
    class Analyzer : TeeAudioProcessor.AudioBufferSink {
        private var encoding = C.ENCODING_INVALID
        private var channels = 0
        private var sampleBytes = 0
        private var selectedChannel = 0
        private var channelPower = FloatArray(0)
        private var stride = 1
        private var window = 1
        private var samples = 0
        private var lowCoefficient = 0f
        private var midCoefficient = 0f
        private var lowPass = 0f
        private var midPass = 0f
        private var bassPower = 0f
        private var midPower = 0f
        private var treblePower = 0f
        private var bassFloor = 0f
        private var smoothed = Silence
        private var listening = false

        private val ring = FloatArray(FFT_SIZE)
        private var ringCursor = 0
        private val fftReal = FloatArray(FFT_SIZE)
        private val fftImag = FloatArray(FFT_SIZE)
        private val smoothedBands = FloatArray(MUSIC_SPECTRUM_BANDS)

        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            this.encoding = encoding
            channels = channelCount.coerceAtLeast(0)
            sampleBytes = when (encoding) {
                C.ENCODING_PCM_8BIT -> 1
                C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
                C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
                C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
                else -> 0
            }
            channelPower = FloatArray(channels)
            stride = (sampleRateHz / 8_000).coerceAtLeast(1)
            val sampleRate = sampleRateHz.coerceAtLeast(1).toFloat() / stride
            window = (sampleRate * 0.024f).toInt().coerceAtLeast(1)
            lowCoefficient = 1f - exp(-1_130f / sampleRate)
            midCoefficient = 1f - exp(-9_425f / sampleRate)
            clear()
            frames.value = Silence
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if (frames.subscriptionCount.value == 0 || sampleBytes == 0 || channels <= 0) {
                if (listening) clear()
                listening = false
                return
            }
            listening = true
            val frameBytes = channels * sampleBytes
            val start = buffer.position()
            val end = buffer.limit() - frameBytes
            if (start > end) return
            if (channels > 1) chooseChannel(buffer, start, end, frameBytes)
            val channelOffset = selectedChannel * sampleBytes
            var index = start
            while (index <= end) {
                val sample = readSample(buffer, index + channelOffset)
                ring[ringCursor] = sample
                ringCursor = (ringCursor + 1) and (FFT_SIZE - 1)
                lowPass += lowCoefficient * (sample - lowPass)
                midPass += midCoefficient * (sample - midPass)
                val mid = midPass - lowPass
                val high = sample - midPass
                bassPower += lowPass * lowPass
                midPower += mid * mid
                treblePower += high * high
                samples++
                if (samples == window) publish()
                index += frameBytes * stride
            }
        }

        // Analyze one channel so out-of-phase stereo does not erase the visual signal.
        private fun chooseChannel(buffer: ByteBuffer, start: Int, end: Int, frameBytes: Int) {
            channelPower.fill(0f)
            val sampleStep = ((end - start) / frameBytes / 20).coerceAtLeast(1) * frameBytes
            for (index in start..end step sampleStep) {
                for (channel in 0 until channels) {
                    val sample = readSample(buffer, index + channel * sampleBytes)
                    channelPower[channel] += sample * sample
                }
            }
            val strongest = channelPower.indices.maxBy { channelPower[it] }
            if (channelPower[strongest] > channelPower[selectedChannel] * 1.35f) {
                selectedChannel = strongest
            }
        }

        private fun readSample(buffer: ByteBuffer, index: Int): Float {
            fun byte(offset: Int) = buffer.get(index + offset).toInt() and 255
            fun signed(offset: Int) = buffer.get(index + offset).toInt()
            fun littleEndianInt() = (signed(3) shl 24) or (byte(2) shl 16) or (byte(1) shl 8) or byte(0)
            return when (encoding) {
                C.ENCODING_PCM_8BIT -> (byte(0) - 128) / 128f
                C.ENCODING_PCM_16BIT -> ((signed(1) shl 8) or byte(0)) / 32768f
                C.ENCODING_PCM_16BIT_BIG_ENDIAN -> ((signed(0) shl 8) or byte(1)) / 32768f
                C.ENCODING_PCM_24BIT -> ((signed(2) shl 16) or (byte(1) shl 8) or byte(0)) / 8388608f
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> ((signed(0) shl 16) or (byte(1) shl 8) or byte(2)) / 8388608f
                C.ENCODING_PCM_32BIT -> littleEndianInt() / 2147483648f
                C.ENCODING_PCM_32BIT_BIG_ENDIAN ->
                    ((signed(0) shl 24) or (byte(1) shl 16) or (byte(2) shl 8) or byte(3)) / 2147483648f
                C.ENCODING_PCM_FLOAT -> Float.fromBits(littleEndianInt()).let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                else -> 0f
            }
        }

        private fun publish() {
            val bass = level(bassPower, 3.3f)
            val mid = level(midPower, 5.0f)
            val treble = level(treblePower, 8.5f)
            val rise = ((bass - bassFloor) * 2.8f).coerceIn(0f, 1f)
            bassFloor += (bass - bassFloor) * 0.08f
            computeSpectrumBands()
            val nextBands = List(MUSIC_SPECTRUM_BANDS) { smoothedBands[it] }
            smoothed = MusicAudioFrame(
                bass = approach(smoothed.bass, bass),
                mid = approach(smoothed.mid, mid),
                treble = approach(smoothed.treble, treble),
                beat = maxOf(rise, smoothed.beat * 0.86f),
                bands = nextBands,
            )
            frames.value = smoothed
            clearWindow()
        }

        private fun computeSpectrumBands() {
            for (i in 0 until FFT_SIZE) {
                val idx = (ringCursor + i) and (FFT_SIZE - 1)
                fftReal[i] = ring[idx] * HANN[i]
                fftImag[i] = 0f
            }
            // 原地基-2 蝶形 FFT（N = 64）
            var j = 0
            for (i in 1 until FFT_SIZE) {
                var bit = FFT_SIZE shr 1
                while ((j and bit) != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = fftReal[i]; fftReal[i] = fftReal[j]; fftReal[j] = tr
                }
            }
            var len = 2
            while (len <= FFT_SIZE) {
                val half = len shr 1
                val angle = -2.0 * PI / len
                val wStepR = cos(angle).toFloat()
                val wStepI = sin(angle).toFloat()
                var start = 0
                while (start < FFT_SIZE) {
                    var wr = 1f
                    var wi = 0f
                    for (k in 0 until half) {
                        val u = start + k
                        val v = u + half
                        val tr = wr * fftReal[v] - wi * fftImag[v]
                        val ti = wr * fftImag[v] + wi * fftReal[v]
                        fftReal[v] = fftReal[u] - tr
                        fftImag[v] = fftImag[u] - ti
                        fftReal[u] += tr
                        fftImag[u] += ti
                        val nextWr = wr * wStepR - wi * wStepI
                        wi = wr * wStepI + wi * wStepR
                        wr = nextWr
                    }
                    start += len
                }
                len = len shl 1
            }

            val norm = 2f / FFT_SIZE
            for (b in 0 until MUSIC_SPECTRUM_BANDS) {
                val s = BAND_START[b]
                val e = BAND_END[b]
                var peakMag = 0f
                for (bin in s..e) {
                    val mag = hypot(fftReal[bin], fftImag[bin]) * norm
                    if (mag > peakMag) peakMag = mag
                }
                val raw = ((peakMag - 0.0025f).coerceAtLeast(0f) * BAND_GAIN[b])
                val shaped = sqrt(raw.coerceIn(0f, 1.4f)).coerceIn(0f, 1f)
                val prev = smoothedBands[b]
                smoothedBands[b] = prev + (shaped - prev) * if (shaped > prev) 0.58f else 0.22f
            }
        }

        private fun level(power: Float, gain: Float): Float =
            ((sqrt(power / samples) - 0.003f) * gain).coerceIn(0f, 1f)

        private fun approach(previous: Float, target: Float): Float =
            previous + (target - previous) * if (target > previous) 0.65f else 0.19f

        private fun clearWindow() {
            samples = 0
            bassPower = 0f
            midPower = 0f
            treblePower = 0f
        }

        private fun clear() {
            clearWindow()
            lowPass = 0f
            midPass = 0f
            bassFloor = 0f
            selectedChannel = 0
            ring.fill(0f)
            ringCursor = 0
            smoothedBands.fill(0f)
            smoothed = Silence
            if (frames.value != Silence) frames.value = Silence
        }
    }
}
