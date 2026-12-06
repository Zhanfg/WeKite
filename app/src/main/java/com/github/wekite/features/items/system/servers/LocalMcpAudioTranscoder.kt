package com.github.wekite.features.items.system.servers

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Converts platform-decodable audio to the AMR-NB storage format consumed by WeMessageApi.sendVoice.
 * It uses only Android's installed codecs; it does not bundle FunBox/Wtonec binaries or proprietary assets.
 */
internal object LocalMcpAudioTranscoder {
    private const val AMR_MIME = "audio/3gpp"
    private const val SAMPLE_RATE = 8_000
    private const val BIT_RATE = 12_200
    private const val FRAME_SAMPLES = 160
    private const val FRAME_BYTES = FRAME_SAMPLES * 2
    private const val MAX_DURATION_MS = 60_000L
    private const val MAX_OUTPUT_SAMPLES = SAMPLE_RATE * 60
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val OPERATION_TIMEOUT_MS = 120_000L
    private val amrMagic = "#!AMR\n".toByteArray(Charsets.US_ASCII)

    data class Result(
        val sourceMime: String,
        val durationMs: Int,
        val outputBytes: Long,
        val encoderName: String
    )

    fun sourceMime(file: File): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    ?.takeIf { it.startsWith("audio/") }
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun sourceDurationMs(file: File): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true &&
                    format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L }?.div(1_000L)
                } else null
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun audioDecoders(): List<String> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filterNot { it.isEncoder }
            .flatMap { it.supportedTypes.asList() }
            .filter { it.startsWith("audio/") }
            .distinct()
            .sorted()
            .take(64)
    }.getOrDefault(emptyList())

    fun hasAmrNbEncoder(): Boolean = runCatching {
        findAmrEncoder() != null
    }.getOrDefault(false)

    fun canDecode(mime: String): Boolean {
        if (mime == "audio/raw" || mime in setOf("audio/wav", "audio/x-wav", "audio/wave")) return true
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    fun canTranscode(mime: String): Boolean = canDecode(mime) && hasAmrNbEncoder()

    fun convertToAmrNb(source: File, destination: File): Result {
        require(source.isFile && source.length() in 1..(10L * 1024 * 1024)) { "invalid audio source" }
        require(source.canonicalFile != destination.canonicalFile) { "source and destination must differ" }
        require(destination.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "cannot create output directory" }
        val startedAt = SystemClock.elapsedRealtime()
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var decoderStarted = false
        var sourceMime = ""
        val resampler = PcmResampler(SAMPLE_RATE, MAX_OUTPUT_SAMPLES)
        try {
            extractor.setDataSource(source.absolutePath)
            val audioTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("no supported audio track")
            val inputFormat = extractor.getTrackFormat(audioTrack)
            sourceMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error("missing audio MIME")
            require(sourceMime == "audio/raw" || canDecode(sourceMime)) { "no Android decoder for $sourceMime" }
            if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                val durationUs = inputFormat.getLong(MediaFormat.KEY_DURATION)
                require(durationUs in 1..(MAX_DURATION_MS * 1_000)) { "audio exceeds 60 seconds" }
            }
            extractor.selectTrack(audioTrack)

            if (sourceMime == "audio/raw") {
                decodeRawPcm(extractor, inputFormat, resampler, startedAt)
            } else {
                decoder = MediaCodec.createDecoderByType(sourceMime)
                decoder.configure(inputFormat, null, null, 0)
                decoder.start()
                decoderStarted = true
                decodeCompressed(extractor, decoder, resampler, startedAt)
            }

            val pcm = resampler.toByteArray()
            require(pcm.isNotEmpty()) { "audio decoder produced no samples" }
            val encoded = encodeAmrNb(pcm, destination, startedAt)
            val duration = destination.inputStream().buffered().use(LocalMcpAmr::durationMs)
            require(duration in 20..60_000) { "encoded AMR duration is invalid" }
            return Result(sourceMime, duration, destination.length(), encoded)
        } catch (error: Exception) {
            destination.delete()
            throw error
        } finally {
            if (decoderStarted) runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun decodeRawPcm(
        extractor: MediaExtractor,
        format: MediaFormat,
        resampler: PcmResampler,
        startedAt: Long
    ) {
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        val converter = PcmBlockConverter(sampleRate, channels, encoding, resampler)
        while (true) {
            checkNotTimedOut(startedAt)
            val sampleSize = extractor.sampleSize
            if (sampleSize < 0L) break
            require(sampleSize in 1L..(1024L * 1024L)) { "raw PCM sample is outside safe bounds" }
            check(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "encrypted audio is unsupported" }
            val buffer = ByteBuffer.allocate(sampleSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            val size = extractor.readSampleData(buffer, 0)
            check(size == sampleSize.toInt()) { "incomplete raw PCM sample" }
            buffer.position(0)
            buffer.limit(size)
            converter.consume(buffer)
            extractor.advance()
        }
        converter.finish()
    }

    private fun decodeCompressed(
        extractor: MediaExtractor,
        decoder: MediaCodec,
        resampler: PcmResampler,
        startedAt: Long
    ) {
        val info = MediaCodec.BufferInfo()
        var inputEos = false
        var outputEos = false
        var converter: PcmBlockConverter? = null
        while (!outputEos) {
            checkNotTimedOut(startedAt)
            if (!inputEos) {
                val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val input = decoder.getInputBuffer(inputIndex) ?: error("decoder input buffer unavailable")
                    input.clear()
                    val expectedSize = extractor.sampleSize
                    if (expectedSize < 0L) {
                        decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEos = true
                    } else {
                        require(expectedSize in 1L..input.remaining().toLong()) { "compressed audio sample exceeds decoder input buffer" }
                        check(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "encrypted audio is unsupported" }
                        val sampleSize = extractor.readSampleData(input, 0)
                        check(sampleSize == expectedSize.toInt()) { "incomplete compressed audio sample" }
                        val partial = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0
                        val flags = if (partial) MediaCodec.BUFFER_FLAG_PARTIAL_FRAME else 0
                        decoder.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), flags)
                        extractor.advance()
                    }
                }
            }

            val outputIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    converter = converterFor(decoder.outputFormat, resampler, converter)
                }
                outputIndex >= 0 -> {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val outputFormat = decoder.getOutputFormat(outputIndex)
                        converter = converterFor(outputFormat, resampler, converter)
                        val output = decoder.getOutputBuffer(outputIndex) ?: error("decoder output buffer unavailable")
                        val view = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                        require(info.offset >= 0 && info.size >= 0 && info.offset + info.size <= view.capacity())
                        view.position(info.offset)
                        view.limit(info.offset + info.size)
                        converter!!.consume(view.slice().order(ByteOrder.LITTLE_ENDIAN))
                    }
                    outputEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    decoder.releaseOutputBuffer(outputIndex, false)
                }
            }
        }
        converter?.finish() ?: error("decoder returned no PCM format")
    }

    private fun converterFor(
        format: MediaFormat,
        resampler: PcmResampler,
        existing: PcmBlockConverter?
    ): PcmBlockConverter {
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        if (existing != null) {
            require(existing.matches(sampleRate, channels, encoding)) { "decoder changed PCM format mid-stream" }
            return existing
        }
        return PcmBlockConverter(sampleRate, channels, encoding, resampler)
    }

    private fun encodeAmrNb(pcm: ByteArray, destination: File, startedAt: Long): String {
        val codecInfo = findAmrEncoder() ?: error("this device has no AMR-NB encoder")
        val paddedSize = ((pcm.size + FRAME_BYTES - 1) / FRAME_BYTES) * FRAME_BYTES
        require(paddedSize in FRAME_BYTES..(MAX_OUTPUT_SAMPLES * 2)) { "audio duration outside supported range" }
        val padded = ByteArray(paddedSize)
        pcm.copyInto(padded)

        val format = MediaFormat.createAudioFormat(AMR_MIME, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES)
        }
        val encoder = MediaCodec.createByCodecName(codecInfo.name)
        var started = false
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            started = true
            BufferedOutputStream(FileOutputStream(destination)).use { output ->
                output.write(amrMagic)
                val info = MediaCodec.BufferInfo()
                var inputOffset = 0
                var inputEos = false
                var outputEos = false
                var firstPayload = true
                while (!outputEos) {
                    checkNotTimedOut(startedAt)
                    if (!inputEos) {
                        val inputIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val input = encoder.getInputBuffer(inputIndex) ?: error("encoder input buffer unavailable")
                            input.clear()
                            if (inputOffset < padded.size) {
                                val capacity = input.capacity() - input.capacity() % FRAME_BYTES
                                require(capacity >= FRAME_BYTES) { "AMR encoder input buffer is too small" }
                                val count = min(capacity, padded.size - inputOffset)
                                input.put(padded, inputOffset, count)
                                val pts = (inputOffset / 2L) * 1_000_000L / SAMPLE_RATE
                                encoder.queueInputBuffer(inputIndex, 0, count, pts, 0)
                                inputOffset += count
                            } else {
                                val pts = (inputOffset / 2L) * 1_000_000L / SAMPLE_RATE
                                encoder.queueInputBuffer(inputIndex, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            }
                        }
                    }

                    val outputIndex = encoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                        outputIndex >= 0 -> {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val buffer = encoder.getOutputBuffer(outputIndex) ?: error("encoder output buffer unavailable")
                                val view = buffer.duplicate()
                                require(info.offset >= 0 && info.size >= 0 && info.offset + info.size <= view.capacity())
                                view.position(info.offset)
                                view.limit(info.offset + info.size)
                                val bytes = ByteArray(info.size)
                                view.get(bytes)
                                val skip = if (firstPayload && bytes.size >= amrMagic.size &&
                                    bytes.copyOfRange(0, amrMagic.size).contentEquals(amrMagic)) amrMagic.size else 0
                                if (skip < bytes.size) output.write(bytes, skip, bytes.size - skip)
                                firstPayload = false
                            }
                            outputEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            encoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }
        } finally {
            if (started) runCatching { encoder.stop() }
            runCatching { encoder.release() }
        }
        require(destination.isFile && destination.length() in (amrMagic.size + 1).toLong()..1_100_000L) {
            "AMR encoder returned an empty or oversized stream"
        }
        destination.inputStream().buffered().use(LocalMcpAmr::durationMs)
        return codecInfo.name
    }

    private fun findAmrEncoder(): MediaCodecInfo? = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
        info.isEncoder && info.supportedTypes.any { it.equals(AMR_MIME, ignoreCase = true) } &&
            runCatching {
                val caps = info.getCapabilitiesForType(AMR_MIME).audioCapabilities
                    ?: return@runCatching false
                caps.isSampleRateSupported(SAMPLE_RATE) && caps.bitrateRange.contains(BIT_RATE) &&
                    caps.maxInputChannelCount >= 1
            }.getOrDefault(false)
    }

    private fun checkNotTimedOut(startedAt: Long) {
        check(SystemClock.elapsedRealtime() - startedAt <= OPERATION_TIMEOUT_MS) { "audio conversion timed out" }
    }

    internal class PcmResampler(
        private val outputRate: Int,
        private val maxOutputSamples: Int
    ) {
        private var inputRate = 0
        private var totalInput = 0L
        private var nextOutputPosition = 0.0
        private var previous = 0f
        private var hasPrevious = false
        private var outputSamples = 0
        private val output = ByteArrayOutputStream()

        fun append(inputSampleRate: Int, mono: FloatArray) {
            require(inputSampleRate in 4_000..192_000)
            if (inputRate == 0) inputRate = inputSampleRate
            require(inputRate == inputSampleRate) { "input sample rate changed mid-stream" }
            val step = inputRate.toDouble() / outputRate.toDouble()
            mono.forEach { raw ->
                val current = raw.coerceIn(-1f, 1f)
                val index = totalInput.toDouble()
                if (!hasPrevious) {
                    emit(current)
                    nextOutputPosition = step
                    hasPrevious = true
                } else {
                    while (nextOutputPosition <= index) {
                        val fraction = (nextOutputPosition - (index - 1.0)).coerceIn(0.0, 1.0)
                        emit((previous + (current - previous) * fraction.toFloat()).coerceIn(-1f, 1f))
                        nextOutputPosition += step
                    }
                }
                previous = current
                totalInput++
            }
        }

        private fun emit(value: Float) {
            require(outputSamples < maxOutputSamples) { "audio exceeds 60 seconds" }
            val scaled = (value * if (value >= 0f) 32767f else 32768f)
                .roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output.write(scaled and 0xff)
            output.write((scaled shr 8) and 0xff)
            outputSamples++
        }

        fun toByteArray(): ByteArray = output.toByteArray()
        fun sampleCount(): Int = outputSamples
    }

    private class PcmBlockConverter(
        private val sampleRate: Int,
        private val channels: Int,
        private val encoding: Int,
        private val resampler: PcmResampler
    ) {
        init {
            require(sampleRate in 4_000..192_000)
            require(channels in 1..8)
            require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                "unsupported decoded PCM encoding: $encoding"
            }
        }

        fun matches(rate: Int, count: Int, pcmEncoding: Int) =
            sampleRate == rate && channels == count && encoding == pcmEncoding

        fun consume(buffer: ByteBuffer) {
            val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            require(buffer.remaining() % (bytesPerSample * channels) == 0) { "PCM buffer is not frame-aligned" }
            val frames = buffer.remaining() / (bytesPerSample * channels)
            val mono = FloatArray(frames)
            if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                val values = buffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                for (frame in 0 until frames) {
                    var sum = 0f
                    repeat(channels) { sum += values.get() }
                    mono[frame] = sum / channels
                }
            } else {
                val values = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (frame in 0 until frames) {
                    var sum = 0f
                    repeat(channels) { sum += values.get() / 32768f }
                    mono[frame] = sum / channels
                }
            }
            resampler.append(sampleRate, mono)
        }

        fun finish() = Unit
    }
}
