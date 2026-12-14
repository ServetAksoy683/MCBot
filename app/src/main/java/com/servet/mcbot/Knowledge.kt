package com.servet.mcbot

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Botun sunucudan öğrendiği her şey burada tutulur ve knowledge.json'a kaydedilir. */
class Knowledge private constructor(private val file: File) {
    private val commands = java.util.TreeMap<String, java.util.TreeSet<String>>()
    private val chat = java.util.ArrayList<String>()
    private val help = java.util.LinkedHashSet<String>()
    @Volatile var sessions = 0

    companion object {
        @Volatile private var inst: Knowledge? = null
        fun get(ctx: Context): Knowledge = inst ?: synchronized(this) {
            inst ?: Knowledge(File(ctx.applicationContext.filesDir, "knowledge.json")).also {
                it.load()
                inst = it
            }
        }
    }

    @Synchronized fun addCommand(name: String, subs: Collection<String> = emptyList()) {
        val n = name.lowercase()
        if (n.contains(':') || n.isEmpty()) return
        commands.getOrPut(n) { java.util.TreeSet() }.addAll(subs)
    }

    @Synchronized fun has(name: String) = commands.containsKey(name.lowercase())
    @Synchronized fun commandCount() = commands.size

    @Synchronized fun addChat(line: String) {
        chat.add(line)
        while (chat.size > 300) chat.removeAt(0)
    }

    @Synchronized fun addHelp(line: String) {
        help.add(line)
        while (help.size > 300) help.remove(help.first())
    }

    @Synchronized fun summary(): String = buildString {
        appendLine("Oturum sayısı: $sessions")
        appendLine("Öğrenilen komut: ${commands.size}")
        appendLine("Kayıtlı sohbet satırı: ${chat.size}")
        appendLine("Yardım satırı: ${help.size}")
        if (help.isNotEmpty()) {
            appendLine()
            appendLine("Son yardım satırları:")
            help.toList().takeLast(15).forEach { appendLine(it) }
        }
    }

    @Synchronized fun commandText(): String =
        if (commands.isEmpty()) "Henüz komut öğrenilmedi. Botu başlat."
        else commands.entries.joinToString("\n") { (k, v) ->
            "/$k" + if (v.isEmpty()) "" else "  →  " + v.take(12).joinToString(", ")
        }

    @Synchronized fun save() {
        try {
            val o = JSONObject()
            o.put("sessions", sessions)
            val c = JSONObject()
            for ((k, v) in commands) c.put(k, JSONArray(v.toList()))
            o.put("commands", c)
            o.put("chat", JSONArray(chat))
            o.put("help", JSONArray(help.toList()))
            file.writeText(o.toString())
        } catch (e: Exception) {
            BotLog.add("Bilgi kaydedilemedi: ${e.message}")
        }
    }

    @Synchronized private fun load() {
        try {
            if (!file.exists()) return
            val o = JSONObject(file.readText())
            sessions = o.optInt("sessions")
            o.optJSONObject("commands")?.let { c ->
                c.keys().forEach { k ->
                    val arr = c.getJSONArray(k)
                    val set = java.util.TreeSet<String>()
                    for (i in 0 until arr.length()) set.add(arr.getString(i))
                    commands[k] = set
                }
            }
            o.optJSONArray("chat")?.let { for (i in 0 until it.length()) chat.add(it.getString(i)) }
            o.optJSONArray("help")?.let { for (i in 0 until it.length()) help.add(it.getString(i)) }
        } catch (e: Exception) {
            // bozuk dosya: sıfırdan başla
        }
    }
}
