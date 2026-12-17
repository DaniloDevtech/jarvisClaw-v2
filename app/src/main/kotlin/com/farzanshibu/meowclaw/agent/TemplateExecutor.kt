package com.farzanshibu.meowclaw.agent

import com.farzanshibu.meowclaw.AppGraph
import com.farzanshibu.meowclaw.UiNode
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed interface TemplateResult {
    data class Success(val detail: String) : TemplateResult
    data class Failed(val reason: String) : TemplateResult
    data class NotApplicable(val reason: String) : TemplateResult
}

/**
 * Patch C: deterministic execution for common task shapes. Zero LLM calls.
 * Runs a fixed sequence against the accessibility tree and the app-launcher.
 * On any mismatch it returns Failed/NotApplicable → TaskExecutor falls through to the LLM loop.
 */
class TemplateExecutor(private val graph: AppGraph) {

    suspend fun run(parsed: ParsedGoal, onProgress: (String) -> Unit): TemplateResult {
        return when (parsed.kind) {
            ParsedGoal.Kind.SEND_MESSAGE -> sendMessage(parsed, onProgress)
            ParsedGoal.Kind.SEARCH -> search(parsed, onProgress)
        }
    }

    private suspend fun ensureAppOpen(app: String, onProgress: (String) -> Unit): Boolean {
        val installed = graph.apps.find(app)
        if (installed == null) {
            onProgress("App not installed: $app")
            return false
        }
        if (graph.screen.currentPackage() == installed.packageName) {
            delay(1000)
            return true
        }
        onProgress("Opening $app")
        val msg = graph.apps.openApp(app)
        if (!msg.startsWith("Opened")) {
            onProgress("Could not open $app: $msg")
            return false
        }
        delay(2500)
        return true
    }

    private fun findTargetNode(target: String): UiNode? {
        val t = target.trim()
        val nodes = graph.screen.lastNodes
        // 1. exact text match (the contact name label)
        nodes.firstOrNull { n -> !n.isEditable && n.text.equals(t, ignoreCase = true) }?.let { return it }
        // 2. text starting with target (short-ish node)
        nodes.firstOrNull { n ->
            !n.isEditable && n.text.startsWith(t, ignoreCase = true) && n.text.length < t.length + 40
        }?.let { return it }
        // 3. contentDescription match
        nodes.firstOrNull { n -> !n.isEditable && n.contentDescription.equals(t, ignoreCase = true) }?.let { return it }
        return null
    }

    private fun findSearchField(): UiNode? = graph.screen.lastNodes.firstOrNull { n ->
        n.text.contains("search", ignoreCase = true) ||
            n.contentDescription.contains("search", ignoreCase = true) ||
            n.hintText.contains("search", ignoreCase = true)
    }

    private fun findEditableField(): UiNode? = graph.screen.lastNodes.firstOrNull { it.isEditable }

    private fun findSendButton(): UiNode? = graph.screen.lastNodes.firstOrNull { n ->
        n.isClickable && (
            n.text.equals("Send", ignoreCase = true) ||
                n.contentDescription.contains("Send", ignoreCase = true)
        )
    }

    private suspend fun clickNode(node: UiNode): Boolean {
        val outcome = graph.steps.run("click_element", buildJsonObject { put("index", node.index) })
        return outcome.success
    }

    /** WhatsApp's contact-info screen — reached after tapping a chat header name or avatar. */
private fun isOnContactCard(): Boolean {
    val nodes = graph.screen.lastNodes
    fun hasLabel(label: String): Boolean = nodes.any { n ->
        n.isClickable &&
            (n.text.equals(label, ignoreCase = true) || n.contentDescription.equals(label, ignoreCase = true))
    }
    val hasMedia = nodes.any {
        it.text.contains("Media", ignoreCase = true) && it.text.contains("links", ignoreCase = true)
    }
    return hasLabel("Voice") && hasLabel("Video") && hasMedia
}

/** True when already inside the target's chat: editable field present + header name near the top. */
private fun isAlreadyInChatWith(target: String): Boolean {
    val nodes = graph.screen.lastNodes
    if (nodes.none { it.isEditable }) return false
    val screenHeight = nodes.maxOfOrNull { it.bounds.bottom } ?: return false
    val headerThreshold = (screenHeight * 0.15).toInt()
    return nodes.any { n ->
        !n.isEditable &&
            (n.text.equals(target, ignoreCase = true) || n.contentDescription.equals(target, ignoreCase = true)) &&
            n.bounds.centerY() < headerThreshold
    }
}

    private suspend fun sendMessage(parsed: ParsedGoal, onProgress: (String) -> Unit): TemplateResult {
        val target = parsed.target ?: return TemplateResult.NotApplicable("No target")
        val payload = parsed.payload ?: return TemplateResult.NotApplicable("No payload")

        if (!ensureAppOpen(parsed.app, onProgress)) {
            return TemplateResult.NotApplicable("Could not open ${parsed.app}")
        }

        graph.screen.describe(null, compressed = false)

        // State check 1: contact card (opened by tapping a header name / avatar) → back to chat list.
        if (isOnContactCard()) {
            onProgress("Pressing back from contact card")
            graph.steps.run("press_back", buildJsonObject { })
            delay(1000)
            graph.screen.describe(null, compressed = false)
        }

        // State check 2: already in the target's chat → skip the find-and-click step.
        if (isAlreadyInChatWith(target)) {
            onProgress("Already in chat with $target")
        } else {
            var targetNode = findTargetNode(target)

            if (targetNode == null) {
                onProgress("Searching for $target")
                val searchField = findSearchField()
                    ?: return TemplateResult.NotApplicable("$target not visible, no search field")
                if (!clickNode(searchField)) return TemplateResult.Failed("Search field click failed")
                delay(700)
                val typeOutcome = graph.steps.run("type_text", buildJsonObject { put("text", target) })
                if (!typeOutcome.success) return TemplateResult.Failed("Search type failed: ${typeOutcome.message}")
                delay(1500)
                graph.screen.describe(null, compressed = false)
                targetNode = findTargetNode(target)
                if (targetNode == null) return TemplateResult.Failed("Search didn't find $target")
            }

            onProgress("Opening chat with $target")
            if (!clickNode(targetNode)) return TemplateResult.Failed("Target click failed")
            delay(1500)
            graph.screen.describe(null, compressed = false)
        }

        val editable = findEditableField() ?: return TemplateResult.Failed("No message input on chat screen")
        onProgress("Typing \"$payload\"")
        val typeOutcome = graph.steps.run("type_text", buildJsonObject { put("text", payload) })
        if (!typeOutcome.success) return TemplateResult.Failed("Type failed: ${typeOutcome.message}")
        delay(800)

        graph.screen.describe(null, compressed = false)
        val sendBtn = findSendButton() ?: return TemplateResult.Failed("No Send button")
        onProgress("Sending")
        if (!clickNode(sendBtn)) return TemplateResult.Failed("Send click failed")
        delay(1000)

        graph.screen.describe(null, compressed = false)
        val verified = graph.screen.lastNodes.any { n ->
            !n.isEditable && n.text.equals(payload, ignoreCase = true)
        }
        return if (verified) {
            TemplateResult.Success("Sent \"$payload\" to $target on ${parsed.app}")
        } else {
            TemplateResult.Success("Clicked Send on ${parsed.app} chat with $target")
        }
    }

    private suspend fun search(parsed: ParsedGoal, onProgress: (String) -> Unit): TemplateResult {
        val query = parsed.payload ?: return TemplateResult.NotApplicable("No query")
        if (!ensureAppOpen(parsed.app, onProgress)) {
            return TemplateResult.NotApplicable("Could not open ${parsed.app}")
        }

        graph.screen.describe(null, compressed = false)
        val searchField = findSearchField()
            ?: return TemplateResult.NotApplicable("No search field in ${parsed.app}")

        onProgress("Searching ${parsed.app} for \"$query\"")
        if (!clickNode(searchField)) return TemplateResult.Failed("Search field click failed")
        delay(700)
        val typeOutcome = graph.steps.run("type_text", buildJsonObject { put("text", query) })
        if (!typeOutcome.success) return TemplateResult.Failed("Query type failed: ${typeOutcome.message}")
        delay(500)
        graph.steps.run("press_enter", buildJsonObject { })
        delay(2000)

        return TemplateResult.Success("Searched ${parsed.app} for \"$query\"")
    }
}
