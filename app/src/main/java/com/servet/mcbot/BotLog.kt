package com.servet.mcbot

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BotLog {
    private val lines = java.util.ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    @Volatile var listener: ((String) -> Unit)? = null

    fun add(msg: String) {
        val line = "[" + synchronized(fmt) { fmt.format(Date()) } + "] " + msg
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > 400) lines.removeFirst()
        }
        listener?.invoke(line)
    }

    fun snapshot(): String = synchronized(lines) { lines.joinToString("\n") }
}

object BotState {
    @Volatile var running = false
    @Volatile var status = "Durdu"
}
