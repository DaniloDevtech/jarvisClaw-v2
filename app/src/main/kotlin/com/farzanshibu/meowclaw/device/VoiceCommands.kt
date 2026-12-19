package com.farzanshibu.meowclaw.device

/** Recognises spoken commands that control the hands-free microphone itself. */
object VoiceCommands {
    private val STOP = Regex(
        "^\\s*(?:please\\s+)?(?:" +
            "stop(?:\\s+(?:listening|the\\s+mic(?:rophone)?|voice|hands.?free|mode))?" +
            "|pause(?:\\s+(?:listening|the\\s+mic(?:rophone)?|voice))?" +
            "|(?:mic(?:rophone)?|voice|listening)\\s+off" +
            "|(?:go\\s+to\\s+)?sleep" +
            "|jarvis[,]?\\s+(?:stop|pause|sleep|stand\\s+by)" +
            ")\\s*[.!?]*\\s*$",
        RegexOption.IGNORE_CASE,
    )

    /** True when [text] is a spoken request to switch the hands-free mic off. */
    fun isStopListening(text: String): Boolean = STOP.matches(text.trim())
}
