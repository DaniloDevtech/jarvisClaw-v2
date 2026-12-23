package com.farzanshibu.meowclaw.agent

/** Level 3 grammar: one parsed command. Sequences are List<TaskCommand>. */
sealed interface TaskCommand {
    data class OpenApp(val name: String) : TaskCommand
    data object Back : TaskCommand
    data object Home : TaskCommand
    data class Scroll(val direction: String, val amount: Float? = null) : TaskCommand
    data class ScrollToEdge(val top: Boolean) : TaskCommand
    data class Tap(val label: String) : TaskCommand
    data class TypeText(val text: String) : TaskCommand
    data object Enter : TaskCommand
    data class SearchInApp(val query: String) : TaskCommand
    data class Wait(val ms: Long) : TaskCommand
    data class Navigate(val url: String) : TaskCommand
    /** Deterministic radio toggle, executed through Shizuku rather than the LLM. */
    data class ToggleRadio(val target: RadioTarget, val on: Boolean) : TaskCommand
    /** L2: repeat the previous command */
    data object Repeat : TaskCommand
    /** L2: repeat the previous scroll with half the amount */
    data object RepeatLess : TaskCommand
}

enum class RadioTarget { WIFI, BLUETOOTH }

data class ParsedGoal(
    val kind: Kind,
    val app: String,
    val target: String? = null,
    val payload: String? = null,
    val commands: List<TaskCommand> = emptyList(),
) {
    enum class Kind { SEND_MESSAGE, SEARCH, COMMAND }
}

object TaskTemplates {
    private val KNOWN_APPS = listOf(
        "WhatsApp", "Telegram", "Signal", "Messages", "Messenger", "Instagram", "Facebook",
        "YouTube", "Chrome", "Play Store", "Google Play", "Gmail", "Maps", "Settings",
        "Camera", "Gallery", "Calculator", "Calendar", "Clock", "Contacts", "Phone", "Drive",
    )

    private val REPEAT_TWICE = Regex("\\s+twice$", RegexOption.IGNORE_CASE)
    private val REPEAT_TIMES = Regex("\\s+(\\d+)\\s+times?$|\\s+(\\d+)\\s*x$", RegexOption.IGNORE_CASE)
    private val TRAILING_REPEAT = Regex(
        """^(.+?)\s+(again|a little more|a bit more|bit more|little more|a tad more|more)\s*$""",
        RegexOption.IGNORE_CASE,
    )

    // Radio toggles are deterministic and must work even when Needle is unavailable.
    private val RADIO_ON_OFF = Regex(
        """^(?:turn|switch)\s+(on|off)\s+(?:the\s+|my\s+)?(wi-?fi|bluetooth)$""",
        RegexOption.IGNORE_CASE,
    )
    private val RADIO_ON_OFF_SUFFIX = Regex(
        """^(?:turn|switch)\s+(?:the\s+|my\s+)?(wi-?fi|bluetooth)\s+(on|off)$""",
        RegexOption.IGNORE_CASE,
    )
    private val RADIO_VERB = Regex(
        """^(enable|disable|activate|deactivate)\s+(?:the\s+|my\s+)?(wi-?fi|bluetooth)$""",
        RegexOption.IGNORE_CASE,
    )
    private val RADIO_BARE = Regex(
        """^(wi-?fi|bluetooth)\s+(on|off)$""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(goal: String): ParsedGoal? {
        val trimmed = goal.trim()
        if (trimmed.isEmpty()) return null

        extractApp(trimmed)?.let { (app, rest) ->
            val cleaned = cleanRest(rest)
            if (cleaned.isNotBlank()) {
                parseSendMessage(app, cleaned)?.let { return it }
                parseSearch(app, cleaned)?.let { return it }
            }
        }

        parseCommandSequence(trimmed)?.let { cmds ->
            return ParsedGoal(ParsedGoal.Kind.COMMAND, app = "", commands = cmds)
        }
        return null
    }

    private fun extractApp(goal: String): Pair<String, String>? {
        val lower = goal.lowercase()
        for (app in KNOWN_APPS) {
            val idx = lower.indexOf(app.lowercase())
            if (idx >= 0) {
                val without = (goal.substring(0, idx) + " " + goal.substring(idx + app.length)).trim()
                return app to without
            }
        }
        val m = Regex("""\b(?:open|launch|start|go to)\s+([A-Z][a-zA-Z]+(?:\s+[A-Z][a-zA-Z]+)?)""").find(goal)
        if (m != null) {
            val app = m.groupValues[1]
            val rest = goal.replace(m.value, "").trim()
            return app to rest
        }
        return null
    }

    private fun cleanRest(rest: String): String {
        var s = rest.trim().trimEnd('.', '!', '?', ',', ';', ':').trim()
        s = s.replace(Regex("""^(?:please\s+)?(?:open|launch|start|go to)\s+""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""^(?:and|then|,|;)\s+""", RegexOption.IGNORE_CASE), "")
        val trailingPrep = Regex(
            """\s+(?:on|in|into|inside(?:\s+of)?|within|via|using|with|through|from)\s*$""",
            RegexOption.IGNORE_CASE,
        )
        while (true) {
            val next = trailingPrep.replace(s, "").trim()
            if (next == s) break
            s = next
        }
        s = s.replace(Regex("""\s+"""), " ")
        return s.trim()
    }

    private fun parseSendMessage(app: String, rest: String): ParsedGoal? {
        val p1 = Regex(
            """send\s+(?:a\s+)?message\s+to\s+(.+?)\s+(?:that\s+|which\s+)?say(?:s|ing)?\s+(.+)""",
            RegexOption.IGNORE_CASE,
        ).find(rest)
        if (p1 != null) {
            val target = p1.groupValues[1].trim().trimEnd(',', ';')
            val payload = p1.groupValues[2].trim().trimEnd('.', '!', '?', ',', ';')
            if (target.isNotEmpty() && payload.isNotEmpty()) {
                return ParsedGoal(ParsedGoal.Kind.SEND_MESSAGE, app, target, payload)
            }
        }
        val p2 = Regex("""send\s+(.+?)\s+to\s+(.+)""", RegexOption.IGNORE_CASE).find(rest)
        if (p2 != null) {
            val payload = p2.groupValues[1].trim().trimEnd('.', '!', '?', ',', ';')
            val target = p2.groupValues[2].trim().trimEnd(',', ';')
            if (payload.equals("a message", ignoreCase = true) || payload.equals("message", ignoreCase = true)) {
                return null
            }
            if (payload.isNotEmpty() && target.isNotEmpty()) {
                return ParsedGoal(ParsedGoal.Kind.SEND_MESSAGE, app, target, payload)
            }
        }
        return null
    }

    private fun parseSearch(app: String, rest: String): ParsedGoal? {
        val m = Regex("""(?:search|find|look up|look for)\s+(?:for\s+)?(.+)""", RegexOption.IGNORE_CASE).find(rest)
        if (m != null) {
            val query = m.groupValues[1].trim()
                .replace(Regex("""\s+(?:on|in|via)\s*$""", RegexOption.IGNORE_CASE), "")
                .trimEnd('.', '!', '?', ',', ';')
                .trim()
            if (query.isNotEmpty()) {
                return ParsedGoal(ParsedGoal.Kind.SEARCH, app, payload = query)
            }
        }
        return null
    }

    // ─── Level 3: compound command sequences ────────────────────

    private fun parseCommandSequence(goal: String): List<TaskCommand>? {
        val parts = splitClauses(goal)
        if (parts.size > 1) {
            val out = mutableListOf<TaskCommand>()
            var allOk = true
            for (p in parts) {
                val cmds = parseCommandSequence(p)
                if (cmds == null) { allOk = false; break }
                out += cmds
            }
            if (allOk && out.isNotEmpty()) return out
        }
        return parseClause(goal)
    }

    private fun splitClauses(goal: String): List<String> {
        val byThen = goal.split(Regex("""\s*(?:,\s*|;\s*|\bthen\b)\s*""", RegexOption.IGNORE_CASE))
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (byThen.size > 1) return byThen
        val byAnd = goal.split(Regex("""\s+and\s+""", RegexOption.IGNORE_CASE))
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (byAnd.size > 1) return byAnd
        TRAILING_REPEAT.matchEntire(goal.trim())?.let { m ->
            return listOf(m.groupValues[1].trim(), m.groupValues[2].trim())
        }
        return listOf(goal)
    }

    private fun radioTarget(raw: String): RadioTarget =
        if (raw.lowercase().replace("-", "") == "wifi") RadioTarget.WIFI else RadioTarget.BLUETOOTH

    private fun parseRadioToggle(s: String): TaskCommand.ToggleRadio? {
        RADIO_ON_OFF.matchEntire(s)?.let { m ->
            return TaskCommand.ToggleRadio(radioTarget(m.groupValues[2]), m.groupValues[1].equals("on", ignoreCase = true))
        }
        RADIO_ON_OFF_SUFFIX.matchEntire(s)?.let { m ->
            return TaskCommand.ToggleRadio(radioTarget(m.groupValues[1]), m.groupValues[2].equals("on", ignoreCase = true))
        }
        RADIO_BARE.matchEntire(s)?.let { m ->
            return TaskCommand.ToggleRadio(radioTarget(m.groupValues[1]), m.groupValues[2].equals("on", ignoreCase = true))
        }
        RADIO_VERB.matchEntire(s)?.let { m ->
            val on = m.groupValues[1].lowercase() in setOf("enable", "activate")
            return TaskCommand.ToggleRadio(radioTarget(m.groupValues[2]), on)
        }
        return null
    }

    private fun parseClause(raw: String): List<TaskCommand>? {
        var s = raw.trim()
            .trimEnd('.', '!', '?', ',', ';', ':')
            .replace(Regex("""^(?:please\s+|jarvis[,]?\s+)""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (s.isEmpty()) return null

        val lowerRaw = s.lowercase()
        if (lowerRaw in setOf("again", "repeat", "do it again", "do that again", "repeat that", "same again")) {
            return listOf(TaskCommand.Repeat)
        }
        if (lowerRaw in setOf("a little more", "a bit more", "bit more", "little more", "a tad more", "more")) {
            return listOf(TaskCommand.RepeatLess)
        }

        var repeat = 1
        if (REPEAT_TWICE.containsMatchIn(s)) {
            repeat = 2
            s = REPEAT_TWICE.replace(s, "").trim()
        }
        REPEAT_TIMES.find(s)?.let { m ->
            val n = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()
            if (n != null) {
                repeat = n.coerceIn(1, 10)
                s = s.removeRange(m.range).trim()
            }
        }
        if (s.isEmpty()) return null

        val lower = s.lowercase()

        parseRadioToggle(s)?.let { return listOf(it) }

        if (lower == "back" || lower == "go back" || lower == "press back" || lower == "navigate back") {
            return listOf(TaskCommand.Back)
        }
        if (lower == "home" || lower == "go home" || lower == "press home") {
            return listOf(TaskCommand.Home)
        }
        if (lower == "enter" || lower == "press enter" || lower == "submit" || lower == "press search") {
            return listOf(TaskCommand.Enter)
        }
        if (lower == "scroll to top" || lower == "go to top") return listOf(TaskCommand.ScrollToEdge(true))
        if (lower == "scroll to bottom" || lower == "go to bottom") return listOf(TaskCommand.ScrollToEdge(false))

        if (lower == "wait") return listOf(TaskCommand.Wait(1000))
        Regex("""^wait\s+(\d+)\s*(?:s|sec|secs|seconds?)?$""", RegexOption.IGNORE_CASE).matchEntire(lower)?.let { m ->
            val n = m.groupValues[1].toLongOrNull()
            if (n != null) return listOf(TaskCommand.Wait(n.coerceIn(1, 10) * 1000))
        }

        Regex("""^(?:search|look)\s+(?:for\s+|up\s+)?(.+)$""", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            val q = m.groupValues[1].trim().trim('"', '\'')
            if (q.isNotEmpty()) return listOf(TaskCommand.SearchInApp(q))
        }

        if (lower == "scroll") return List(repeat) { TaskCommand.Scroll("down") }
        Regex("""^(?:scroll|swipe)\s+(up|down|left|right)$""", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            return List(repeat) { TaskCommand.Scroll(m.groupValues[1].lowercase()) }
        }

        Regex("""^(?:tap|click|press|touch)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            val label = m.groupValues[1].trim().trim('"', '\'')
            if (label.isNotEmpty()) return List(repeat) { TaskCommand.Tap(label) }
        }

        Regex("""^(?:type|write|say)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            val text = m.groupValues[1].trim().trim('"', '\'')
            if (text.isNotEmpty()) return listOf(TaskCommand.TypeText(text))
        }

        // URL navigation — must come BEFORE OpenApp, otherwise "open wikipedia.com"
        // is eaten by the greedy app-name regex and tries to find an app "wikipedia.com".
        Regex("""^(?:go\s+to|navigate\s+to|visit|browse(?:\s+to)?|open)\s+(?:the\s+)?(.+)$""", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            val target = m.groupValues[1].trim().trim('"', '\'')
            if (target.contains('.') && !target.contains(' ')) {
                return listOf(TaskCommand.Navigate(target))
            }
        }

        Regex("""^(?:open|launch|start)\s+(?:the\s+|my\s+)?(.+?)(?:\s+app)?$""", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty()) return listOf(TaskCommand.OpenApp(name))
        }

        return null
    }
}
