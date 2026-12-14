// app/src/main/kotlin/com/farzanshibu/meowclaw/llm/cactus/CactusNative.kt
package com.farzanshibu.meowclaw.llm.cactus

import android.system.Os
import android.util.Log

fun interface CactusTokenCallback {
    fun onToken(token: String, tokenId: Int)
}

private fun disableCloud() {
    runCatching {
        Os.setenv("CACTUS_NO_CLOUD_TELE", "1", true)
        Os.setenv("CACTUS_DISABLE_CLOUD_HANDOFF", "1", true)
    }
}

internal object CactusV2Native {
    val loaded: Boolean = runCatching {
        disableCloud()
        System.loadLibrary("cactus_engine")
    }.onFailure { Log.w("CactusV2", "Runtime unavailable: ${it.message}") }.isSuccess

    @JvmStatic external fun nativeInit(modelPath: String, corpusDir: String?, cacheIndex: Boolean): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeReset(handle: Long)
    @JvmStatic external fun nativeStop(handle: Long)
    @JvmStatic external fun nativeComplete(
        handle: Long, messagesJson: String, responseBuffer: ByteArray, optionsJson: String?,
        toolsJson: String?, callback: CactusTokenCallback?, pcmData: ByteArray?,
    ): Int

    // --- ADD THIS FUNCTION ---
    @JvmStatic external fun nativeTranscribe(
        handle: Long, audioPath: String?, prompt: String?, optionsJson: String?,
        callback: CactusTokenCallback?, pcmData: ByteArray?
    ): String
    
    @JvmStatic external fun nativeGetLastError(): String
    @JvmStatic external fun nativeSetTelemetryEnvironment(framework: String?, cacheLocation: String?, version: String?)
}

// ... (CactusV1Native remains the same) ...
