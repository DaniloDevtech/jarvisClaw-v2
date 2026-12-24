package com.farzanshibu.meowclaw.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.farzanshibu.meowclaw.data.ChatMessage
import com.farzanshibu.meowclaw.data.ReplySource
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor

@Composable
fun MessageBubble(message: ChatMessage) {
    if (message.content.isEmpty()) return
    val c = Brutal.colors
    val isUser = message.isUser
    if (message.isProgress) {
        Text(
            "▸ " + message.content.removePrefix("⏳ "),
            Modifier.padding(start = 6.dp, top = 2.dp, bottom = 2.dp),
            fontSize = 12.sp, fontFamily = Brutal.Mono, color = c.muted,
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        // Streaming text is re-measured on every token. A fixed width and plain
        // text keep that height growth monotonic; Markdown is applied at the end.
        val bubbleWidth = if (!isUser && message.isStreaming) Modifier.width(330.dp) else Modifier.widthIn(max = 330.dp)
        Column(
            bubbleWidth.padding(end = Brutal.Shadow, bottom = Brutal.Shadow)
                .brutal(if (isUser) c.yellow else c.surface, c.ink, c.shadow, 14.dp)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            if (isUser) {
                Text(message.content, color = c.onAccent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            } else {
                if (message.isStreaming) {
                    SelectionContainer {
                        Text(
                            message.content,
                            color = c.ink,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                } else {
                    SelectionContainer {
                        Markdown(
                            // Tool output is line-based; markdown would join single lines into one paragraph.
                            if (message.actionResult != null) message.content.replace("\n", "  \n") else message.content,
                            colors = markdownColor(text = c.ink),
                        )
                    }
                }
                val result = message.actionResult
                if (result != null || message.source != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        result?.let {
                            Tag(
                                it.actionType.replace('_', ' '),
                                if (it.success) c.green else c.red,
                                icon = if (it.success) Icons.Rounded.Check else Icons.Rounded.Close,
                            )
                        }
                        SourceTag(message.source, message.latencyMs)
                    }
                }
                if (message.taskDurationMs != null || message.tokensPerSecond != null) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        message.taskDurationMs?.let { Tag("total · ${formatDuration(it)}", c.purple) }
                        message.tokensPerSecond?.let { speed ->
                            val tokens = message.totalTokens?.let { "$it tok · " }.orEmpty()
                            Tag("$tokens${formatSpeed(speed)} tok/s", c.orange, icon = Icons.Rounded.Bolt)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceTag(source: ReplySource?, latencyMs: Long?) {
    val c = Brutal.colors
    val time = latencyMs?.let { " · ${formatDuration(it)}" }.orEmpty()
    when (source) {
        ReplySource.NEEDLE -> Tag("needle$time", c.green, icon = Icons.Rounded.Bolt)
        ReplySource.LOCAL -> Tag("on-device$time", c.yellow, icon = Icons.Rounded.Memory)
        ReplySource.LLM -> Tag("api$time", c.blue, icon = Icons.Rounded.Cloud)
        else -> Unit
    }
}

fun formatDuration(ms: Long): String {
    if (ms < 1_000) return "$ms ms"
    val totalSeconds = ms / 1_000
    if (totalSeconds < 60) return "%.1f s".format(ms / 1000.0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes < 60) "${minutes}m ${seconds}s" else "${minutes / 60}h ${minutes % 60}m"
}

fun formatSpeed(tokensPerSecond: Double): String = "%.1f".format(tokensPerSecond)
