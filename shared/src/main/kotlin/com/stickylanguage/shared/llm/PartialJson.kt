package com.stickylanguage.shared.llm

/**
 * Makes a valid JSON document out of the start of one that is still being generated.
 * Only finished values are kept: the text is cut after the last complete value and the
 * objects / arrays still open at that point are closed. A half-written string is dropped.
 */
object PartialJson {

    private class Level(val isObject: Boolean) {
        /** Only meaningful for objects: true when the next string is a key. */
        var expectKey: Boolean = isObject
    }

    /** Returns null when [text] does not yet contain any complete value. */
    fun close(text: String): String? {
        val stack = ArrayDeque<Level>()
        var cutAt = -1
        var cutClosers = ""
        var inString = false
        var stringIsKey = false
        var escaped = false

        fun markCut(endExclusive: Int) {
            cutAt = endExclusive
            cutClosers = stack.reversed().joinToString("") { if (it.isObject) "}" else "]" }
        }

        for (i in text.indices) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> {
                        inString = false
                        if (stringIsKey) stack.lastOrNull()?.expectKey = false else markCut(i + 1)
                    }
                }
                continue
            }
            when (ch) {
                '"' -> {
                    inString = true
                    stringIsKey = stack.lastOrNull()?.let { it.isObject && it.expectKey } ?: false
                }
                '{', '[' -> {
                    stack.addLast(Level(isObject = ch == '{'))
                    markCut(i + 1)
                }
                '}', ']' -> {
                    if (stack.isEmpty()) return null
                    stack.removeLast()
                    markCut(i + 1)
                }
                ',' -> {
                    // The value before the comma is complete (covers numbers / true / false / null).
                    markCut(i)
                    stack.lastOrNull()?.let { if (it.isObject) it.expectKey = true }
                }
            }
        }
        if (cutAt < 0) return null
        return text.substring(0, cutAt) + cutClosers
    }
}
