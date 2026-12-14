package com.farzanshibu.meowclaw.agent

import android.content.Context
import java.io.File

class MemoryManager(context: Context) {
    private val memoryFile = File(context.filesDir, "jarvis_memory.txt")

    @Synchronized
    fun saveFact(fact: String) {
        val clean = fact.trim().replace('\n', ' ')
        if (clean.length < 3) return
        // Skip duplicates (case-insensitive)
        if (listFacts().any { it.equals(clean, ignoreCase = true) }) return
        memoryFile.appendText("$clean\n")
    }

    @Synchronized
    fun listFacts(): List<String> {
        if (!memoryFile.exists()) return emptyList()
        return memoryFile.readLines().map { it.trim() }.filter { it.isNotBlank() }
    }

    @Synchronized
    fun deleteFact(fact: String): Boolean {
        val existing = listFacts()
        val remaining = existing.filterNot { it.equals(fact.trim(), ignoreCase = true) }
        if (remaining.size == existing.size) return false
        memoryFile.writeText(remaining.joinToString("\n", postfix = if (remaining.isEmpty()) "" else "\n"))
        return true
    }

    @Synchronized
    fun clear() {
        if (memoryFile.exists()) memoryFile.delete()
    }

    /** Every fact, capped. Memory is short — include all of it in task context. */
    fun getAllContext(): String {
        val facts = listFacts().takeLast(50)
        return facts.joinToString("\n")
    }

    /** Kept for compatibility; keyword-filtered subset. */
    fun getRelevantContext(goal: String): String {
        val facts = listFacts()
        if (facts.isEmpty()) return ""
        val words = goal.lowercase().split(Regex("\\W+")).filter { it.length > 3 }
        val relevant = facts.filter { fact -> words.any { it in fact.lowercase() } }
        return relevant.joinToString("\n")
    }
}
