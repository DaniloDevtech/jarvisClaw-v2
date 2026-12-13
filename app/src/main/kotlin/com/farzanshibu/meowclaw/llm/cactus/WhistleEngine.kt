package com.farzanshibu.meowclaw.llm.cactus

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.farzanshibu.meowclaw.device.Toaster
import com.farzanshibu.meowclaw.llm.ChatTurn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class WhistleEngine(
    private val localLlm: LocalLlm, 
    private val models: LocalModelManager,
    private val toaster: Toaster // <--- ADDED TOASTER
) {

    @SuppressLint("MissingPermission")
    suspend fun listenAndTranscribe(): String? = withContext(Dispatchers.IO) {
        val model = LocalModelCatalog.byId("whistle-stt") ?: return@withContext null
        if (!models.isReady(model)) {
            toaster.show("Whistle model is not ready!")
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

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            toaster.show("Mic failed to initialize!")
            return@withContext null
        }

        val audioData = ByteArrayOutputStream()
        val buffer = ByteArray(bufferSize)

        try {
            toaster.show("Listening...") // <--- VISUAL FEEDBACK
            recorder.startRecording()
            
            val endTime = System.currentTimeMillis() + 4000
            while (System.currentTimeMillis() < endTime) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    audioData.write(buffer, 0, read)
                }
            }
        } catch (e: Exception) {
            toaster.show("Recording error: ${e.message}")
            return@withContext null
        } finally {
            recorder.stop()
            recorder.release()
        }

        val pcmBytes = audioData.toByteArray()
        if (pcmBytes.isEmpty()) {
            toaster.show("No audio recorded!")
            return@withContext null
        }
        
        toaster.show("Transcribing ${pcmBytes.size / 1000} KB...") // <--- VISUAL FEEDBACK

        try {
            val turns = listOf(ChatTurn("user", "Transcribe this audio."))
            
            val result = localLlm.complete(
                model = model,
                system = null,
                turns = turns,
                pcmData = pcmBytes
            )
            
            if (result.text.isBlank()) {
                toaster.show("Cactus returned empty text.")
                return@withContext null
            }
            
            toaster.show("Heard: ${result.text}") // <--- VISUAL FEEDBACK
            return@withContext result.text
            
        } catch (e: Exception) {
    val msg = e.message ?: "Unknown error"
    // Show the first 50 chars in the toast so it doesn't get cut off
    toaster.show("Cactus: ${msg.take(50)}")
    Log.e("WhistleEngine", "Full Cactus Error: $msg")
    return@withContext null
       }
    }
}
