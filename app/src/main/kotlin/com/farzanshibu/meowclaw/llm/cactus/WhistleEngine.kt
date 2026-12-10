package com.farzanshibu.meowclaw.llm.cactus

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class WhistleEngine(private val localLlm: LocalLlm, private val models: LocalModelManager) {

    @SuppressLint("MissingPermission")
    suspend fun listenAndTranscribe(): String? = withContext(Dispatchers.IO) {
        val model = LocalModelCatalog.byId("whistle-stt") ?: return@withContext null
        if (!models.isReady(model)) return@withContext null

        val sampleRate = 16000
        val bufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        val audioData = ByteArrayOutputStream()
        val buffer = ByteArray(bufferSize)

        recorder.startRecording()
        
        // Record for 4 seconds (you can make this dynamic later with VAD)
        val endTime = System.currentTimeMillis() + 4000
        while (System.currentTimeMillis() < endTime) {
            val read = recorder.read(buffer, 0, buffer.size)
            if (read > 0) {
                audioData.write(buffer, 0, read)
            }
        }

        recorder.stop()
        recorder.release()

        val pcmBytes = audioData.toByteArray()
        if (pcmBytes.isEmpty()) return@withContext null

        // Call Cactus natively. Note: we pass null for text/image, and the PCM data for audio.
        try {
            val result = localLlm.complete(
                model = model,
                system = null,
                turns = emptyList(),
                pcmData = pcmBytes
            )
            return@withContext result.text
        } catch (e: Exception) {
            return@withContext null
        }
    }
}
