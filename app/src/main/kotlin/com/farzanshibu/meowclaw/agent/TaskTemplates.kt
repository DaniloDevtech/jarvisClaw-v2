package com.farzanshibu.meowclaw.agent

/**
 * Patch C: parses simple goals like "open WhatsApp and send a message to Agu that says Hi"
 * into a structured intent that [TemplateExecutor] can run deterministically with zero LLM calls.
 * Returns null on anything ambiguous → TaskExecutor falls through to the LLM loop.
 */
data class ParsedGoal(
    val kind: Kind,
    val app: String,
    val target: String? = null,
    val payload: String? = null,
) {
    enum class Kind { SEND_MESSAGE, SEARCH }
}

object TaskTemplates {
    private val KNOWN_APPS = listOf(
        "WhatsApp", "Telegram", "Signal", "Messages", "Messenger", "Instagram", "Facebook",
        "YouTube", "Chrome", "Play Store", "Google Play", "Gmail", "Maps", "Settings",
        "Camera", "Gallery", "Calculator", "Calendar", "Clock", "Contacts", "Phone", "Drive",
    )

    fun parse(goal: String): ParsedGoal? {
        val (app, rest) = extractApp(goal) ?: return null
        val cleaned = cleanRest(rest)
        if (cleaned.isBlank()) return null

        parseSendMessage(app, cleaned)?.let { return it }
        parseSearch(app, cleaned)?.let { return it }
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
        // Fallback: "open <Name>" / "launch <Name>"
        val m = Regex("""\b(?:open|launch|start|go to)\s+([A-Z][a-zA-Z]+(?:\s+[A-Z][a-zA-Z]+)?)""").find(goal)
        if (m != null) {
            val app = m.groupValues[1]
            val rest = goal.replace(m.value, "").trim()
            return app to rest
        }
        return null
    }

    private fun cleanRest(rest: String): String {
    var s = rest.trim()
    s = s.replace(Regex("""^(?:please\s+)?(?:open|launch|start|go to)\s+""", RegexOption.IGNORE_CASE), "")
    s = s.replace(Regex("""^(?:and|then|,|;)\s+""", RegexOption.IGNORE_CASE), "")
    // Trailing locative prepositions left behind after the app name was extracted:
    // "send Hi to Agu inside WhatsApp" → extractApp removes "WhatsApp" → rest = "…Agu inside".
    s = s.replace(
        Regex("""\s+(?:on|in|into|inside(?:\s+of)?|within|via|using|with|through|from)\s*$""", RegexOption.IGNORE_CASE),
        "",
    )
    s = s.replace(Regex("""\s+"""), " ")
    return s.trim()
}

    private fun parseSendMessage(app: String, rest: String): ParsedGoal? {
        // "send (a) message to X (that|which)? says/saying Y"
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
        // "send Y to X"
        val p2 = Regex("""send\s+(.+?)\s+to\s+(.+)""", RegexOption.IGNORE_CASE).find(rest)
        if (p2 != null) {
            val payload = p2.groupValues[1].trim().trimEnd('.', '!', '?', ',', ';')
            val target = p2.groupValues[2].trim().trimEnd(',', ';')
            // "send a message to Agu" (no payload) is incomplete — bail.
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
}
