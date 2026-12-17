package com.farzanshibu.meowclaw.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class PendingConfirmation(
    val title: String,
    val description: String,
)

/**
 * Safety gate: pauses the task and asks the user to confirm before an irreversible action.
 * Risky actions: send, delete, pay, post, uninstall, type into a password field.
 *
 * The gate suspends the caller on `confirm()`; the UI (dialog or notification) shows the
 * prompt and calls `approve()`/`reject()`. Auto-rejects after [timeoutMs] if unanswered.
 */
class SafetyGate {
    private val _pending = MutableStateFlow<PendingConfirmation?>(null)
    val pending: StateFlow<PendingConfirmation?> = _pending.asStateFlow()

    /** Called with a non-null value when a confirmation opens, and null when it closes. */
    var onPending: ((PendingConfirmation?) -> Unit)? = null

    private var active: CompletableDeferred<Boolean>? = null
    private val lock = Mutex()

    suspend fun confirm(title: String, description: String, timeoutMs: Long = 60_000): Boolean {
        return lock.withLock {
            val deferred = CompletableDeferred<Boolean>()
            active = deferred
            val pendingValue = PendingConfirmation(title, description)
            _pending.value = pendingValue
            onPending?.invoke(pendingValue)
            try {
                withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
            } finally {
                _pending.value = null
                onPending?.invoke(null)
                active = null
            }
        }
    }

    fun approve() { active?.complete(true) }
    fun reject() { active?.complete(false) }

    companion object {
        private val RISKY_WORDS = setOf(
            "send", "delete", "remove", "erase",
            "pay", "buy", "purchase", "checkout", "transfer",
            "post", "publish", "tweet", "repost",
            "uninstall", "block", "report",
        )
        private val RISKY_PHRASES = setOf(
            "sign out", "log out", "log off", "sign off",
        )

        fun isRiskyLabel(label: String): Boolean {
            if (label.isBlank()) return false
            val lower = label.lowercase().trim()
            if (lower in RISKY_PHRASES) return true
            return lower.split(Regex("\\W+")).any { it in RISKY_WORDS }
        }
    }
}
