package com.chris.mingalarpar.ui.screens.auth

object TermsTextPolicy {
    fun paragraphs(content: String): List<String> {
        val normalized = content.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return emptyList()
        val blocks = normalized.split(Regex("\\n[ \\t]*\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        return if (blocks.size > 1) blocks else normalized.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }
}
