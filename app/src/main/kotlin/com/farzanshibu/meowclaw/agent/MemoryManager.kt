package com.farzanshibu.meowclaw.agent

import android.content.Context
import java.io.File

class MemoryManager(context: Context) {
    private val memoryFile = File(context.filesDir, "jarvis_memory.txt")

    fun saveFact(fact: String) {
        memoryFile.appendText("$fact\n")
    }

    fun getRelevantContext(goal: String): String {
        if (!memoryFile.exists()) return ""
        val facts = memoryFile.readLines().filter { it.isNotBlank() }
        // Basic keyword matching. If the goal shares words with the memory, include it.
        val words = goal.lowercase().split(Regex("\\W+")).filter { it.length > 3 }
        val relevant = facts.filter { fact -> 
            words.any { word -> fact.lowercase().contains(word) } 
        }
        return if (relevant.isNotEmpty()) relevant.joinToString("\n") else ""
    }
}
