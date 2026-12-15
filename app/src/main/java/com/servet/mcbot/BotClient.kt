package com.servet.mcbot

import android.content.SharedPreferences
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.Session
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class BotConfig(val host: String, val port: Int, val name: String, val password: String)

private val PLAIN = PlainTextComponentSerializer.plainText()

/** Paket sınıflarını isimle/yansıma (reflection) ile kullanıyoruz: kütüphane alt paketleri değişse de derleme kırılmasın. */
private fun call(o: Any?, method: String): Any? =
    try { o?.javaClass?.getMethod(method)?.invoke(o) } catch (e: Throwable) { null }

private fun textOf(v: Any?): String? = when (v) {
    is Component -> PLAIN.serialize(v)
    is String -> v
    else -> null
}

object Pk {
    private const val BASE = "org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound."
    private val prefixes = listOf("", "player.", "level.", "inventory.", "entity.")

    fun find(simple: String): Class<*>? {
        for (p in prefixes) {
            try { return Class.forName(BASE + p + simple) } catch (e: ClassNotFoundException) { }
        }
        return null
    }

    fun create(simple: String, vararg args: Any?): Packet? {
        val c = find(simple) ?: return null
        val ctor = c.constructors.firstOrNull { it.parameterCount == args.size } ?: return null
        return ctor.newInstance(*args) as? Packet
    }
}

/** Giriş/kayıt sonrası sunucu mesajlarını anlamak için kalıplar. Sunucu mesajların farklıysa buradan düzenle. */
object AuthText {
    val already = Regex("zaten kay|already regist|уже зарегистр|kayıtlısın")
    val success = Regex("başarıyla|giriş yapıldı|giriş başarılı|kayıt başarılı|successfully|logged in|успешн")
    val wrong = Regex("yanlış|wrong password|incorrect|invalid password|неверн")
    val askRegister = Regex("/sregister|kayıt ol|please register|зарегистр")
    val askLogin = Regex("/slogin|giriş yap|please log|log in|войд")
}

class BotClient(
    private val cfg: BotConfig,
    private val kb: Knowledge,
    private val prefs: SharedPreferences
) {
    private val exec = Executors.newScheduledThreadPool(2)

    @Volatile private var session: Session? = null
    @Volatile private var stopped = false
    @Volatile private var joined = false
    @Volatile private var authed = false
    @Volatile private var wrongPw = false
    @Volatile private var authAttempts = 0
    @Volatile private var lastAuthSent = 0L
    @Volatile private var helpUntil = 0L

    private val queue = ConcurrentLinkedQueue<String>()
    private val queued = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val helpPages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val safeCommands = listOf(
        "help", "?", "rules", "kurallar", "info", "bilgi", "yardim", "yardım",
        "list", "motd", "discord", "site", "website"
    )
    private val cmdRe = Regex("(?<![\\w:/.])/([A-Za-z][A-Za-z0-9_-]{1,31})")
    private val pageRe = Regex("\\((\\d+)/(\\d+)\\)")

    // ---------------------------------------------------------------- yaşam döngüsü

    fun start() {
        stopped = false
        BotState.running = true
        connect()
        exec.scheduleWithFixedDelay(Runnable { safe { discoveryTick() } }, 20, 20, TimeUnit.SECONDS)
        exec.scheduleWithFixedDelay(Runnable { safe { afkTick() } }, 40, 40, TimeUnit.SECONDS)
        exec.scheduleWithFixedDelay(Runnable { safe { kb.save() } }, 60, 60, TimeUnit.SECONDS)
    }

    fun stop() {
        stopped = true
        joined = false
        authed = false
        try { session?.disconnect("Bot durduruldu") } catch (e: Throwable) { }
        exec.shutdownNow()
        kb.save()
        BotState.running = false
        BotState.status = "Durdu"
        BotLog.add("Bot durduruldu")
    }

    private fun safe(block: () -> Unit) {
        try { block() } catch (e: Throwable) { BotLog.add("hata: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun later(ms: Long, block: () -> Unit) {
        if (stopped) return
        try { exec.schedule(Runnable { safe(block) }, ms, TimeUnit.MILLISECONDS) } catch (e: Throwable) { }
    }

    private fun connect() {
        if (stopped) return
        joined = false
        authed = false
        BotState.status = "Bağlanıyor..."
        BotLog.add("Bağlanılıyor: ${cfg.host}:${cfg.port} (${cfg.name})")
        Thread {
            try {
                val s = newSession(cfg.host, cfg.port, MinecraftProtocol(cfg.name))
                session = s
                s.addListener(object : SessionAdapter() {
                    override fun packetReceived(session: Session, packet: Packet) {
                        try { handle(packet) } catch (e: Throwable) {
                            BotLog.add("paket hatası: ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }

                    override fun disconnected(event: DisconnectedEvent) {
                        onDisconnected(event)
                    }
                })
                connectSession(s)
            } catch (e: Throwable) {
                BotLog.add("Bağlantı hatası: ${e.javaClass.simpleName}: ${e.message}")
                scheduleReconnect()
            }
        }.start()
    }

    private fun scheduleReconnect() {
        if (stopped) return
        BotState.status = "15 sn sonra yeniden bağlanacak"
        later(15000) { connect() }
    }

    private fun onDisconnected(event: DisconnectedEvent) {
        joined = false
        authed = false
        val reason = textOf(call(event, "getReason")) ?: "?"
        BotLog.add("Bağlantı koptu: $reason")
        (call(event, "getCause") as? Throwable)?.let { BotLog.add("  neden: ${it.javaClass.simpleName}: ${it.message}") }
        kb.save()
        scheduleReconnect()
    }

    // ---------------------------------------------------------------- paketler

    private fun handle(p: Packet) {
        when (p.javaClass.simpleName) {
            "ClientboundLoginPacket" -> onJoin()
            "ClientboundSystemChatPacket", "ClientboundDisguisedChatPacket" -> {
                if (call(p, "isOverlay") == true) return
                val t = textOf(call(p, "getContent")) ?: textOf(call(p, "getMessage"))
                if (t != null) onText(t)
            }
            "ClientboundPlayerChatPacket" -> {
                val body = textOf(call(p, "getUnsignedContent")) ?: textOf(call(p, "getContent")) ?: ""
                val who = textOf(call(p, "getName")) ?: "?"
                onText("<$who> $body")
            }
            "ClientboundCommandsPacket" -> onCommands(p)
            "ClientboundPlayerPositionPacket" -> confirmTeleport(p)
        }
    }

    private fun confirmTeleport(p: Packet) {
        val id = (call(p, "getTeleportId") ?: call(p, "getId")) as? Int ?: return
        val pk = Pk.create("ServerboundAcceptTeleportationPacket", id) ?: return
        session?.send(pk)
    }

    private fun onJoin() {
        joined = true
        authed = false
        wrongPw = false
        authAttempts = 0
        queue.clear(); queued.clear(); helpPages.clear()
        kb.sessions++
        BotState.status = "Sunucuda — giriş yapılıyor"
        BotLog.add("✔ Sunucuya girildi")
        later(2500) { authStep() }
        later(14000) { authFallback() }
    }

    /** Komut ağacından sunucudaki komutları (ve alt komutları) öğrenir. */
    private fun onCommands(p: Packet) {
        val nodes = call(p, "getNodes") as? Array<*> ?: return
        val first = (call(p, "getFirstNodeIndex") as? Int) ?: 0
        val root = nodes.getOrNull(first) ?: return
        val rootKids = call(root, "getChildIndices") as? IntArray ?: return
        var n = 0
        for (ci in rootKids) {
            val node = nodes.getOrNull(ci) ?: continue
            val name = call(node, "getName") as? String ?: continue
            val subs = ArrayList<String>()
            (call(node, "getChildIndices") as? IntArray)?.forEach { k ->
                val kn = nodes.getOrNull(k)
                val kname = call(kn, "getName") as? String
                val type = call(kn, "getType")?.toString()
                if (kname != null && type == "LITERAL") subs.add(kname)
            }
            kb.addCommand(name, subs)
            n++
        }
        BotLog.add("Komut ağacı alındı ($n komut, toplam öğrenilen: ${kb.commandCount()})")
        if (authed) refillQueue()
    }

    // ---------------------------------------------------------------- metin / giriş

    private fun onText(raw: String) {
        val line = raw.trim()
        if (line.isEmpty()) return
        BotLog.add("« $line")
        kb.addChat(line)
        if (System.currentTimeMillis() < helpUntil) learnFromHelp(line)
        if (!authed && !wrongPw) authFromText(line.lowercase())
    }

    private fun isRegistered() = prefs.getBoolean("registered", false)
    private fun setRegistered(v: Boolean) { prefs.edit().putBoolean("registered", v).apply() }

    private fun authFromText(low: String) {
        when {
            AuthText.wrong.containsMatchIn(low) -> {
                wrongPw = true
                BotState.status = "Şifre yanlış!"
                BotLog.add("⚠ Sunucu şifreyi yanlış buldu, giriş denemeleri durdu. Şifreyi düzeltip yeniden başlat.")
            }
            AuthText.already.containsMatchIn(low) -> { setRegistered(true); later(2600) { authStep() } }
            AuthText.success.containsMatchIn(low) -> { setRegistered(true); onAuthed() }
            else -> {
                val reg = AuthText.askRegister.containsMatchIn(low)
                val log = AuthText.askLogin.containsMatchIn(low)
                if (reg && !log) { setRegistered(false); later(2600) { authStep() } }
                else if (log && !reg) { setRegistered(true); later(2600) { authStep() } }
            }
        }
    }

    private fun authStep() {
        if (!joined || authed || stopped || wrongPw) return
        val now = System.currentTimeMillis()
        if (now - lastAuthSent < 2500) return
        if (authAttempts >= 4) {
            BotLog.add("⚠ Giriş 4 kez denendi, durdum. Şifreyi / sunucu mesajlarını kontrol et.")
            return
        }
        authAttempts++
        lastAuthSent = now
        if (isRegistered()) sendCommand("slogin ${cfg.password}", "slogin ***")
        else sendCommand("sregister ${cfg.password} ${cfg.password}", "sregister *** ***")
    }

    /** Onay mesajı gelmezse (plugin sessizse) giriş yapılmış varsay. */
    private fun authFallback() {
        if (joined && !authed && !wrongPw && authAttempts > 0) {
            BotLog.add("Onay mesajı gelmedi, giriş yapılmış varsayılıyor")
            setRegistered(true)
            onAuthed()
        }
    }

    private fun onAuthed() {
        if (authed) return
        authed = true
        BotState.status = "Çalışıyor — keşfediyor"
        BotLog.add("✔ Giriş tamam, keşif başlıyor")
        refillQueue()
    }

    // ---------------------------------------------------------------- öğrenme

    private fun refillQueue() {
        for (c in safeCommands) {
            if ((kb.commandCount() == 0 || kb.has(c)) && queued.add(c)) queue.add(c)
        }
    }

    private fun discoveryTick() {
        if (!joined || !authed) return
        val c = queue.poll()
        if (c == null) {
            if (BotState.status.contains("keşfediyor")) BotState.status = "Çalışıyor — keşif tamam, dinliyor"
            return
        }
        helpUntil = System.currentTimeMillis() + 7000
        sendCommand(c)
    }

    private fun learnFromHelp(line: String) {
        kb.addHelp(line)
        cmdRe.findAll(line).forEach { kb.addCommand(it.groupValues[1]) }
        val m = pageRe.find(line)
        if (m != null) {
            val total = m.groupValues[2].toIntOrNull() ?: return
            for (pg in 2..minOf(total, 10)) {
                val c = "help $pg"
                if (helpPages.add(c)) queue.add(c)
            }
        }
    }

    private fun afkTick() {
        if (!joined || !authed) return
        val hand = try {
            Class.forName("org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand").enumConstants?.firstOrNull()
        } catch (e: Throwable) { null } ?: return
        val pk = Pk.create("ServerboundSwingPacket", hand) ?: return
        session?.send(pk)
    }

    // ---------------------------------------------------------------- gönderme

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (t.startsWith("/")) sendCommand(t) else sendChat(t)
    }

    private fun sendCommand(cmd: String, show: String = cmd) {
        val c = cmd.removePrefix("/")
        val p = Pk.create("ServerboundChatCommandPacket", c)
        if (p == null) { BotLog.add("HATA: komut paketi bulunamadı (kütüphane sürümü farklı olabilir)"); return }
        session?.send(p)
        BotLog.add(">> /" + show.removePrefix("/"))
    }

    private fun sendChat(text: String) {
        val p = Pk.create("ServerboundChatPacket", text, java.time.Instant.now(), 0L, null, 0, java.util.BitSet())
        if (p == null) { BotLog.add("HATA: sohbet paketi oluşturulamadı (kütüphane sürümü farklı olabilir)"); return }
        session?.send(p)
        BotLog.add(">> $text")
    }
}
