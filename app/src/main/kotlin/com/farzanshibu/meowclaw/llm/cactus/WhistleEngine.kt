package com.farzanshibu.meowclaw.llm.cactus

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.farzanshibu.meowclaw.llm.ChatTurn // <--- We need this import!
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class WhistleEngine(private val localLlm: LocalLlm, private val models: LocalModelManager) {

    @SuppressLint("MissingPermission")
    suspend fun listenAndTranscribe(): String? = withContext(Dispatchers.IO) {
        val model = LocalModelCatalog.byId("whistle-stt") ?: return@withContext null
        if (!models.isReady(model)) {
            Log.e("WhistleEngine", "Whistle model is not ready!")
            return@withContext null
        }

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

        try {
            recorder.startRecording()
            Log.d("WhistleEngine", "Started recording...")
            val endTime = System.currentTimeMillis() + 4000
            while (System.currentTimeMillis() < endTime) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    audioData.write(buffer, 0, read)
                }
            }
        } catch (e: Exception) {
            Log.e("WhistleEngine", "Recording error", e)
            return@withContext null
        } finally {
            recorder.stop()
            recorder.release()
        }

        val pcmBytes = audioData.toByteArray()
        if (pcmBytes.isEmpty()) {
            Log.e("WhistleEngine", "No audio recorded!")
            return@withContext null
        }
        
        Log.d("WhistleEngine", "Recorded ${pcmBytes.size} bytes. Sending to Cactus...")

        try {
            // NEW: We give the model a dummy prompt so it knows what to do!
            val turns = listOf(ChatTurn("user", "Transcribe this audio."))
            
            val result = localLlm.complete(
                model = model,
                system = null,
                turns = turns, // <--- Pass the dummy turn here
                pcmData = pcmBytes
            )
            
            Log.d("WhistleEngine", "Cactus returned: '${result.text}'")
            return@withContext result.text.ifBlank { null }
        } catch (e: Exception) {
            Log.e("WhistleEngine", "Cactus native error", e)
            return@withContext null
        }
    }
}
