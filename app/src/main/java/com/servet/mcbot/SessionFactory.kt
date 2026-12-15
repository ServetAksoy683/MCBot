package com.servet.mcbot

import org.geysermc.mcprotocollib.network.Session
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol
import java.lang.reflect.Modifier
import java.net.InetSocketAddress

/** Kütüphane sürümleri arasında oturum sınıfı değiştiği için yansıma ile oluşturur. */
fun newSession(host: String, port: Int, protocol: MinecraftProtocol): Session {
    val addr = InetSocketAddress(host, port)
    val names = listOf(
        "org.geysermc.mcprotocollib.network.ClientNetworkSession",
        "org.geysermc.mcprotocollib.network.tcp.TcpClientSession",
        "org.geysermc.mcprotocollib.network.tcp.ClientNetworkSession"
    )

    fun argFor(t: Class<*>): Any? = when {
        t == String::class.java -> host
        t == Int::class.javaPrimitiveType || t == Int::class.javaObjectType -> port
        t == Boolean::class.javaPrimitiveType -> false
        t.isPrimitive -> 0
        t.isAssignableFrom(protocol.javaClass) && t != Any::class.java -> protocol
        t.isAssignableFrom(InetSocketAddress::class.java) -> addr
        else -> null
    }

    var lastErr: Throwable? = null
    for (n in names) {
        val c = try { Class.forName(n) } catch (e: ClassNotFoundException) { continue }
        val cands = ArrayList<Pair<Int, () -> Any?>>()
        for (m in c.methods) {
            if (m.name != "create" || !Modifier.isStatic(m.modifiers)) continue
            val args = m.parameterTypes.map { argFor(it) }
            cands.add(args.count { it == null } to { m.invoke(null, *args.toTypedArray()) })
        }
        for (k in c.constructors) {
            val args = k.parameterTypes.map { argFor(it) }
            cands.add(args.count { it == null } to { k.newInstance(*args.toTypedArray()) })
        }
        for ((_, f) in cands.sortedBy { it.first }) {
            try {
                val r = f()
                if (r is Session) return r
            } catch (e: Throwable) { lastErr = e }
        }
    }
    throw IllegalStateException("Oturum olusturulamadi: $lastErr")
}

/** connect() imzası sürüme göre değiştiği için yansıma ile çağırır. */
fun connectSession(s: Any) {
    val m = s.javaClass.methods.filter { it.name == "connect" }.minByOrNull { it.parameterCount }
        ?: throw IllegalStateException("connect metodu bulunamadi")
    val args = m.parameterTypes.mapIndexed { i, t ->
        if (t == Boolean::class.javaPrimitiveType) (i == 0) else null
    }
    m.invoke(s, *args.toTypedArray())
}
