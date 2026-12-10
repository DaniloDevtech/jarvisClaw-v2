package com.farzanshibu.meowclaw.device

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.farzanshibu.meowclaw.R
import com.farzanshibu.meowclaw.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Runs `adb shell`-level commands through Shizuku when it is installed and authorised. */
class ShizukuShell {
    val isAvailable: Boolean
        get() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    val hasPermission: Boolean
        get() = isAvailable && !Shizuku.isPreV11() &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    val isReady: Boolean get() = hasPermission

    suspend fun requestPermission(): Boolean {
        if (!isAvailable) return false
        if (hasPermission) return true
        return withTimeoutOrNull(60_000) {
            suspendCancellableCoroutine { cont ->
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != REQUEST_CODE) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (cont.isActive) cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                cont.invokeOnCancellation { Shizuku.removeRequestPermissionResultListener(listener) }
                Shizuku.requestPermission(REQUEST_CODE)
            }
        } ?: false
    }

    /** Returns stdout (or stderr) of [command], or a message starting with "Error". */
    suspend fun run(command: String, timeoutSeconds: Long = 15): String = withContext(Dispatchers.IO) {
        if (!isAvailable) return@withContext "Error: Shizuku is not running. Please start Shizuku first."
        if (!hasPermission && !requestPermission()) return@withContext "Error: Shizuku permission denied."
        try {
            // Shizuku 13 keeps newProcess private; it remains the simplest way
            // to run a one-shot shell command without a bound user service.
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
            ).apply { isAccessible = true }
            val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                return@withContext "Error: command timed out"
            }
            val out = process.inputStream.bufferedReader().readText().trim()
            val err = process.errorStream.bufferedReader().readText().trim()
            when {
                out.isNotEmpty() -> out
                err.isNotEmpty() -> if (process.exitValue() != 0) "Error: $err" else err
                else -> "Command executed (no output)"
            }
        } catch (e: Exception) {
            "Error running command: ${e.cause?.message ?: e.message}"
        }
    }

    suspend fun succeeded(command: String): Boolean = !run(command).startsWith("Error")

    companion object {
        private const val REQUEST_CODE = 4711
    }
}

class Notifier(private val context: Context) {
    init {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_TASKS, "Task Completions", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Notifications for when a task completes" },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Agent running", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while MeowClaw works in the background" },
        )
    }

    private var nextId = 1000

    fun canPost(): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED || android.os.Build.VERSION.SDK_INT < 33

    fun taskFinished(title: String, body: String) {
        if (!canPost()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_TASKS)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(nextId++, notification) }
    }

    fun serviceNotification(text: String, actions: List<NotificationCompat.Action> = emptyList()) =
        NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("MeowClaw")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .apply { actions.forEach(::addAction) }
            .build()

    fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL_TASKS = "task_completion_channel"
        const val CHANNEL_SERVICE = "agent_service_channel"
    }
}

class Toaster(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    fun show(message: String) {
        main.post { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }
}

/** Text-to-speech for spoken replies. */
class Speaker(context: Context) {
    @Volatile private var ready = false
    private lateinit var tts: TextToSpeech

    /** Called with true when speech starts and false when it ends, so the microphone can pause. */
    var onSpeaking: ((Boolean) -> Unit)? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.getDefault()
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { onSpeaking?.invoke(true) }
                    override fun onDone(utteranceId: String?) { onSpeaking?.invoke(false) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { onSpeaking?.invoke(false) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) { onSpeaking?.invoke(false) }
                })
                ready = true
            }
        }
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        // Markdown symbols read badly aloud.
        val plain = text.replace(Regex("[*_#`>|]"), "").take(TextToSpeech.getMaxSpeechInputLength() - 1)
        tts.speak(plain, TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    fun stop() {
        tts.stop()
    }
}

/**
 * Hands-free voice: keeps recognising speech, one utterance after another,
 * until turned off — across apps and while a task runs. Each utterance goes
 * to [onUtterance]. Paused while the agent itself speaks so it doesn't hear
 * its own replies. Recognition needs the main thread; every entry point posts to it.
 */
class HandsFreeVoice(
    private val context: Context, 
    private val onUtterance: (String) -> Unit,
    private val whistleEngine: com.farzanshibu.meowclaw.llm.cactus.WhistleEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val activeFlow = MutableStateFlow(false)
    val active: StateFlow<Boolean> = activeFlow.asStateFlow()
    val isActive: Boolean get() = activeFlow.value

    private var listenJob: Job? = null
    private var paused = false

    val isAvailable: Boolean get() = true // Our Cactus STT is always available

    fun hasPermission() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun start() {
        if (activeFlow.value || !hasPermission()) return
        activeFlow.value = true
        listenLoop()
    }

    fun stop() {
        activeFlow.value = false
        listenJob?.cancel()
    }

    fun toggle() = if (activeFlow.value) stop() else start()

    fun pause(pause: Boolean) {
        paused = pause
        if (pause) {
            listenJob?.cancel()
        } else if (activeFlow.value) {
            listenLoop()
        }
    }

    private fun listenLoop() {
        if (!activeFlow.value || paused) return
        listenJob?.cancel()
        listenJob = scope.launch {
            while (activeFlow.value && !paused) {
                // This calls our new on-device Cactus Whistle model
                val text = whistleEngine.listenAndTranscribe()
                if (!text.isNullOrBlank()) {
                    onUtterance(text)
                }
                delay(500) // Small gap between listens
            }
        }
    }
}
