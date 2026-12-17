package com.hermes.chat

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Microfono → WAV 16 kHz mono PCM16 pronto per POST /v1/audio/transcriptions.
 * (formato che whisper capta senza transcoding)
 */
class WavRecorder(private val sampleRate: Int = 16_000) {
    private var record: android.media.AudioRecord? = null
    private var thread: Thread? = null
    private val buffer = ByteArrayOutputStream()

    fun start(): Boolean = runCatching {
        // Nessuna registrazione precedente deve restare appesa (native + thread).
        cancel()
        val min = android.media.AudioRecord.getMinBufferSize(
            sampleRate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
        )
        val rec = android.media.AudioRecord(
            android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, 3200),
        )
        if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() } // microfono occupato: la istanza va comunque liberata
            return false
        }
        buffer.reset()
        try {
            rec.startRecording()
        } catch (e: Exception) {
            runCatching { rec.release() }
            throw e
        }
        record = rec
        thread = Thread {
            val chunk = ShortArray(512)
            while (record === rec && rec.recordingState == android.media.AudioRecord.RECORDSTATE_RECORDING) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n > 0) {
                    val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until n) bb.putShort(chunk[i])
                    buffer.write(bb.array())
                }
            }
        }.also { it.isDaemon = true; it.start() }
        true
    }.getOrDefault(false)

    /** Restituisce il WAV completo (header incluso) e ferma la registrazione. */
    fun stop(): ByteArray {
        val rec = record ?: return ByteArray(0)
        record = null
        runCatching { if (rec.recordingState == android.media.AudioRecord.RECORDSTATE_RECORDING) rec.stop() }
        runCatching { rec.release() }
        thread?.join(500)
        val pcm = buffer.toByteArray()
        val out = ByteArrayOutputStream(44 + pcm.size)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()); header.putInt(36 + pcm.size); header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()); header.putInt(16); header.putShort(1)
        header.putShort(1); header.putInt(sampleRate); header.putInt(sampleRate * 2)
        header.putShort(2); header.putShort(16)
        header.put("data".toByteArray()); header.putInt(pcm.size)
        out.write(header.array()); out.write(pcm)
        return out.toByteArray()
    }

    fun cancel() {
        record?.let { runCatching { it.stop() }; runCatching { it.release() } }
        record = null
        buffer.reset()
    }
}
