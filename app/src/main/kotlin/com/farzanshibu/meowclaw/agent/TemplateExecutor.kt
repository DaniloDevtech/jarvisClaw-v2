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

    /** L2: last command executed by the grammar, remembered for "again" / "a little more". */
    private var lastCommand: TaskCommand? = null
    /** L2: package where the last command ran — for "again" after switching to JarvisClaw. */
    private var lastPackage: String? = null

    suspend fun run(parsed: ParsedGoal, onProgress: (String) -> Unit): TemplateResult {
        return when (parsed.kind) {
            ParsedGoal.Kind.SEND_MESSAGE -> sendMessage(parsed, onProgress)
            ParsedGoal.Kind.SEARCH -> search(parsed, onProgress)
            ParsedGoal.Kind.COMMAND -> runCommands(parsed.commands, onProgress)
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

    // ─── Level 3: run a compound command sequence ────────────────

    private suspend fun runCommands(commands: List<TaskCommand>, onProgress: (String) -> Unit): TemplateResult {
        if (commands.isEmpty()) return TemplateResult.NotApplicable("Empty command sequence")
        var done = 0
        for (rawCmd in commands) {
            // L2: for a Repeat/RepeatLess issued while we're inside JarvisClaw (after
            // TaskExecutor's own-screen home press), reopen the app where the last command ran.
            if (rawCmd is TaskCommand.Repeat || rawCmd is TaskCommand.RepeatLess) {
                val wanted = lastPackage
                val cur = graph.screen.currentPackage()
                if (wanted != null && wanted != cur && wanted != graph.context.packageName) {
                    onProgress("Reopening previous app")
                    graph.apps.openPackage(wanted)
                    delay(2500)
                }
            }

            // L2: resolve Repeat / RepeatLess against the previous executed command
            val cmd: TaskCommand = when (rawCmd) {
                is TaskCommand.Repeat -> lastCommand
                    ?: return TemplateResult.NotApplicable("Nothing to repeat — no previous command")
                is TaskCommand.RepeatLess -> {
                    val base = lastCommand
                        ?: return TemplateResult.NotApplicable("Nothing to repeat — no previous command")
                    if (base !is TaskCommand.Scroll) {
                        return TemplateResult.NotApplicable("'A little more' only works after a scroll")
                    }
                    val newAmount = ((base.amount ?: 0.5f) * 0.5f).coerceAtLeast(0.1f)
                    TaskCommand.Scroll(base.direction, newAmount)
                }
                else -> rawCmd
            }

            when (cmd) {
                is TaskCommand.OpenApp -> {
                    onProgress("Opening ${cmd.name}")
                    val msg = graph.apps.openApp(cmd.name)
                    if (!msg.startsWith("Opened")) return TemplateResult.Failed(msg)
                    delay(2500)
                }
                TaskCommand.Back -> {
                    onProgress("Back")
                    val o = graph.steps.run("press_back", buildJsonObject { })
                    if (!o.success) return TemplateResult.Failed(o.message)
                    delay(700)
                }
                TaskCommand.Home -> {
                    onProgress("Home")
                    val o = graph.steps.run("press_home", buildJsonObject { })
                    if (!o.success) return TemplateResult.Failed(o.message)
                    delay(900)
                }
                is TaskCommand.Scroll -> {
                    val pct = cmd.amount?.let { " (${(it * 100).toInt()}%)" } ?: ""
                    onProgress("Scroll ${cmd.direction}$pct")
                    graph.screen.describe(null, compressed = false)
                    val params = buildJsonObject {
                        put("direction", cmd.direction)
                        cmd.amount?.let { put("amount", it) }
                    }
                    val o = graph.steps.run("scroll", params)
                    if (!o.success) return TemplateResult.Failed(o.message)
                    delay(600)
                }
                is TaskCommand.ScrollToEdge -> {
                    val dir = if (cmd.top) "up" else "down"
                    onProgress("Scroll to ${if (cmd.top) "top" else "bottom"}")
                    repeat(6) {
                        graph.screen.describe(null, compressed = false)
                        val o = graph.steps.run("scroll", buildJsonObject { put("direction", dir) })
                        if (o.success) delay(350)
                    }
                }
                is TaskCommand.Tap -> {
                    onProgress("Tap \"${cmd.label}\"")
                    val o = graph.steps.run("click_text", buildJsonObject { put("text", cmd.label) })
                    if (!o.success) return TemplateResult.Failed(o.message)
                    delay(800)
                }
                is TaskCommand.TypeText -> {
                    onProgress("Type \"${cmd.text}\"")
                    val o = graph.steps.run("type_text", buildJsonObject { put("text", cmd.text) })
                    if (!o.success) return TemplateResult.Failed(o.message)
                    delay(600)
                }
                TaskCommand.Enter -> {
                    onProgress("Enter")
                    val o = graph.steps.run("press_enter", buildJsonObject { })
                    if (!o.success) return TemplateResult.Failed(o.message)
                    delay(800)
                }
                is TaskCommand.Navigate -> {
                    val target = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(cmd.url)) cmd.url else "https://${cmd.url}"
                    onProgress("Opening $target")
                    val result = graph.apps.openUrl(cmd.url)
                    if (result.startsWith("Error") || result.startsWith("Cannot")) {
                        return TemplateResult.Failed(result)
                    }
                    delay(2500)
                }
                is TaskCommand.SearchInApp -> {
                    onProgress("Searching for \"${cmd.query}\"")
                    graph.screen.describe(null, compressed = false)
                    val field = findSearchField() ?: return TemplateResult.NotApplicable("No search field on screen")
                    val co = clickNode(field)
                    if (!co.success) return TemplateResult.Failed("Search field click failed")
                    delay(700)
                    val to = graph.steps.run("type_text", buildJsonObject { put("text", cmd.query) })
                    if (!to.success) return TemplateResult.Failed(to.message)
                    delay(500)
                    graph.steps.run("press_enter", buildJsonObject { })
                    delay(1500)
                }
                is TaskCommand.Wait -> {
                    onProgress("Waiting")
                    delay(cmd.ms)
                }
                is TaskCommand.ToggleRadio -> {
                    val label = when (cmd.target) {
                        RadioTarget.WIFI -> "Wi-Fi"
                        RadioTarget.BLUETOOTH -> "Bluetooth"
                    }
                    val service = if (cmd.target == RadioTarget.WIFI) "wifi" else "bluetooth"
                    val setting = if (cmd.target == RadioTarget.WIFI) "wifi_on" else "bluetooth_on"
                    val onOff = if (cmd.on) "on" else "off"
                    onProgress("Turning $onOff $label")
                    if (!graph.shell.isAvailable) {
                        return TemplateResult.NotApplicable("$label requires Shizuku")
                    }
                    val result = graph.shell.run(
                        "svc $service ${if (cmd.on) "enable" else "disable"}; echo EXIT:\$?",
                    )
                    // The remote Process can misreport its wait/exit status even though the
                    // command ran. Read back the system setting as the source of truth.
                    if (!graph.shell.isReady) return TemplateResult.NotApplicable(result)
                    val wanted = if (cmd.on) "1" else "0"
                    var state = ""
                    var attempts = 0
                    while (attempts < 6) {
                        state = graph.shell.run("settings get global $setting").trim()
                            .lineSequence().lastOrNull()?.trim().orEmpty()
                        if (state == wanted) break
                        delay(400)
                        attempts++
                    }
                    if (state != wanted) {
                        return TemplateResult.Failed("$label did not turn $onOff: $result")
                    }
                }
                TaskCommand.Repeat, TaskCommand.RepeatLess -> Unit
            }
            // Remember for next "again" / "a little more"
            lastCommand = cmd
            // Remember which app we were acting in (ignore JarvisClaw's own screen)
            graph.screen.currentPackage()?.takeIf { it != graph.context.packageName }?.let { lastPackage = it }
            done++
        }
        return TemplateResult.Success("Ran $done command(s)")
    }
}
