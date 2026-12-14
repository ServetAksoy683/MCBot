package com.servet.mcbot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var statusView: TextView
    private val ui = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            statusView.text = if (BotState.running) "● " + BotState.status else "○ Durdu"
            ui.postDelayed(this, 1000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun edit(hintText: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(this).apply {
            hint = hintText
            setText(value)
            inputType = type
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 15f
            isSingleLine = true
        }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.BLACK)
        setBackgroundColor(Color.WHITE)
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: android.view.View): LinearLayout {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (v in views) {
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            r.addView(v, lp)
        }
        return r
    }

    private fun show(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("Kapat", null).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        window.statusBarColor = Color.BLACK
        val sp = getSharedPreferences("bot", MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(14), dp(14), dp(14), dp(10))
        }
        val title = TextView(this).apply { text = "MC Bot"; textSize = 22f; setTextColor(Color.WHITE) }
        root.addView(title)

        val hostE = edit("Sunucu adresi (ör. play.sunucu.com)", sp.getString("host", "") ?: "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val portE = edit("Port", sp.getString("port", "25565") ?: "25565", InputType.TYPE_CLASS_NUMBER)
        val nameE = edit("Bot adı", sp.getString("name", "SBot") ?: "SBot")
        val passE = edit("Bot şifresi", sp.getString("pass", "") ?: "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)

        val hostRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hostRow.addView(hostE, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        hostRow.addView(portE, LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(hostRow)
        root.addView(nameE)
        root.addView(passE)

        val startB = btn("▶ Start") {
            var host = hostE.text.toString().trim()
            var port = portE.text.toString().trim()
            val name = nameE.text.toString().trim()
            val pass = passE.text.toString()
            if (host.contains(":")) {
                port = host.substringAfter(":")
                host = host.substringBefore(":")
            }
            if (host.isEmpty() || name.isEmpty() || pass.isEmpty()) {
                Toast.makeText(this, "Adres, bot adı ve şifre gerekli", Toast.LENGTH_SHORT).show()
                return@btn
            }
            sp.edit().putString("host", host).putString("port", port.ifEmpty { "25565" })
                .putString("name", name).putString("pass", pass).apply()
            if (BotState.running) {
                Toast.makeText(this, "Bot zaten çalışıyor", Toast.LENGTH_SHORT).show()
            } else {
                startForegroundService(Intent(this, BotService::class.java).setAction(BotService.ACTION_START))
            }
        }
        val stopB = btn("■ Stop") {
            startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
        }
        root.addView(row(startB, stopB))

        val cmdB = btn("Komutlar") { show("Öğrenilen komutlar", Knowledge.get(this).commandText()) }
        val infoB = btn("Bilgi") { show("Öğrenilen bilgiler", Knowledge.get(this).summary()) }
        root.addView(row(cmdB, infoB))

        statusView = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); setPadding(dp(4), dp(6), dp(4), dp(6)) }
        root.addView(statusView)

        scroll = ScrollView(this)
        logView = TextView(this).apply {
            setTextColor(Color.rgb(200, 200, 200))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        scroll.addView(logView)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val sendE = edit("Komut (/...) ya da sohbet yaz", "")
        val sendB = btn("Gönder") {
            val t = sendE.text.toString()
            val c = BotService.client
            if (c == null) Toast.makeText(this, "Bot çalışmıyor", Toast.LENGTH_SHORT).show()
            else { c.send(t); sendE.setText("") }
        }
        val sendRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sendRow.addView(sendE, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        sendRow.addView(sendB, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(sendRow)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        logView.text = BotLog.snapshot()
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        BotLog.listener = { line ->
            runOnUiThread {
                logView.append(line + "\n")
                if (logView.length() > 40000) logView.text = BotLog.snapshot()
                scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
        ui.post(ticker)
    }

    override fun onPause() {
        BotLog.listener = null
        ui.removeCallbacks(ticker)
        super.onPause()
    }
}
