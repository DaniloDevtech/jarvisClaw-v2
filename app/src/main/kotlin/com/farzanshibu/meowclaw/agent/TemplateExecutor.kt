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
    data class Cancelled(val reason: String) : TemplateResult
    data class NotFound(val reason: String) : TemplateResult
}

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
        nodes.firstOrNull { n -> !n.isEditable && n.text.equals(t, ignoreCase = true) }?.let { return it }
        nodes.firstOrNull { n ->
            !n.isEditable && n.text.startsWith(t, ignoreCase = true) && n.text.length < t.length + 40
        }?.let { return it }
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

    private suspend fun clickNode(node: UiNode): StepOutcome {
        return graph.steps.run("click_element", buildJsonObject { put("index", node.index) })
    }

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

        if (isOnContactCard()) {
            onProgress("Pressing back from contact card")
            graph.steps.run("press_back", buildJsonObject { })
            delay(1000)
            graph.screen.describe(null, compressed = false)
        }

        if (isAlreadyInChatWith(target)) {
            onProgress("Already in chat with $target")
        } else {
            var targetNode = findTargetNode(target)

            if (targetNode == null) {
                onProgress("Searching for $target")
                val searchField = findSearchField()
                    ?: return TemplateResult.NotApplicable("$target not visible, no search field")
                val searchOutcome = clickNode(searchField)
                if (!searchOutcome.success) return TemplateResult.Failed("Search field click failed")
                delay(700)
                val typeOutcome = graph.steps.run("type_text", buildJsonObject { put("text", target) })
                if (!typeOutcome.success) return TemplateResult.Failed("Search type failed: ${typeOutcome.message}")
                delay(1500)
                graph.screen.describe(null, compressed = false)
                targetNode = findTargetNode(target)
                if (targetNode == null) {
                    // Definitive: the search ran and returned nothing. Don't fall through to the LLM —
                    // it would only wander on the search-results screen (and might type the payload
                    // "Hi" instead of the target). Single press_back clears search back to the chat list
                    // without a second back exiting WhatsApp entirely.
                    onProgress("Rolling back failed search")
                    graph.steps.run("press_back", buildJsonObject { })
                    delay(600)
                    return TemplateResult.NotFound("Contact \"$target\" not found in ${parsed.app}")
                }
            }

            onProgress("Opening chat with $target")
            val targetOutcome = clickNode(targetNode)
            if (!targetOutcome.success) return TemplateResult.Failed("Target click failed")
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
        val sendOutcome = clickNode(sendBtn)
        if (!sendOutcome.success) {
            return if (sendOutcome.cancelled) TemplateResult.Cancelled("User declined to send")
            else TemplateResult.Failed("Send click failed")
        }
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
        val searchOutcome = clickNode(searchField)
        if (!searchOutcome.success) return TemplateResult.Failed("Search field click failed")
        delay(700)
        val typeOutcome = graph.steps.run("type_text", buildJsonObject { put("text", query) })
        if (!typeOutcome.success) return TemplateResult.Failed("Query type failed: ${typeOutcome.message}")
        delay(500)
        graph.steps.run("press_enter", buildJsonObject { })
        delay(2000)

        return TemplateResult.Success("Searched ${parsed.app} for \"$query\"")
    }
}
