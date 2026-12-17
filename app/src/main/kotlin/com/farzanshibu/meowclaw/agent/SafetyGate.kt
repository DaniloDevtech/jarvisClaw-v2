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
 * Risky actions: send message, delete, pay, post, uninstall, type into password field.
 *
 * The gate suspends the caller on `confirm()`; the UI shows a dialog and calls `approve()`/`reject()`.
 * Auto-rejects after [timeoutMs] (default 60s) if the user does not answer.
 */
class SafetyGate {
    private val _pending = MutableStateFlow<PendingConfirmation?>(null)
    val pending: StateFlow<PendingConfirmation?> = _pending.asStateFlow()

    private var active: CompletableDeferred<Boolean>? = null
    private val lock = Mutex()

    suspend fun confirm(title: String, description: String, timeoutMs: Long = 60_000): Boolean {
        return lock.withLock {
            val deferred = CompletableDeferred<Boolean>()
            active = deferred
            _pending.value = PendingConfirmation(title, description)
            try {
                withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
            } finally {
                _pending.value = null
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

        /** True when [label] looks like an irreversible action (e.g. "Send", "Delete all"). */
        fun isRiskyLabel(label: String): Boolean {
            if (label.isBlank()) return false
            val lower = label.lowercase().trim()
            if (lower in RISKY_PHRASES) return true
            return lower.split(Regex("\\W+")).any { it in RISKY_WORDS }
        }
    }
}
