package com.servet.mcbot

import org.geysermc.mcprotocollib.network.Session
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol
import java.lang.reflect.Modifier
import java.net.InetSocketAddress

private const val PKG = "org.geysermc.mcprotocollib.network."

private fun allClassNames(): List<String> {
    val out = ArrayList<String>()
    try {
        val cl = Session::class.java.classLoader?.toString() ?: ""
        val paths = Regex("zip file \"([^\"]+)\"").findAll(cl).map { it.groupValues[1] }.toList()
        for (p in paths) {
            try {
                @Suppress("DEPRECATION")
                val df = dalvik.system.DexFile(p)
                val e = df.entries()
                while (e.hasMoreElements()) out.add(e.nextElement())
                df.close()
            } catch (t: Throwable) { }
        }
    } catch (t: Throwable) { }
    return out
}

fun newSession(host: String, port: Int, protocol: MinecraftProtocol): Session {
    val addr = InetSocketAddress(host, port)
    val loader = Session::class.java.classLoader

    fun argFor(t: Class<*>): Any? = when {
        t == String::class.java -> host
        t == Int::class.javaPrimitiveType || t == Int::class.javaObjectType -> port
        t == Boolean::class.javaPrimitiveType -> false
        t.isPrimitive -> 0
        t.isAssignableFrom(protocol.javaClass) && t != Any::class.java -> protocol
        t.isAssignableFrom(InetSocketAddress::class.java) -> addr
        else -> null
    }

    val scanned = allClassNames().filter { it.startsWith(PKG) && !it.contains('$') }
    val names = LinkedHashSet<String>()
    names.add(PKG + "ClientNetworkSession")
    names.addAll(scanned.filter { it.contains("Client") })
    names.addAll(scanned.filter { it.contains("Session") })

    var lastErr: Throwable? = null
    for (n in names) {
        val c = try { Class.forName(n, false, loader) } catch (e: Throwable) { continue }
        val cands = ArrayList<Pair<Int, () -> Any?>>()
        for (m in c.methods) {
            if (!Modifier.isStatic(m.modifiers)) continue
            if (!Session::class.java.isAssignableFrom(m.returnType)) continue
            val args = m.parameterTypes.map { argFor(it) }
            cands.add(args.count { it == null } to { m.invoke(null, *args.toTypedArray()) })
        }
        if (!c.isInterface && !Modifier.isAbstract(c.modifiers) && Session::class.java.isAssignableFrom(c)) {
            for (k in c.constructors) {
                val args = k.parameterTypes.map { argFor(it) }
                cands.add(args.count { it == null } to { k.newInstance(*args.toTypedArray()) })
            }
        }
        for ((_, f) in cands.sortedBy { it.first }) {
            try {
                val r = f()
                if (r is Session) return r
            } catch (e: Throwable) { lastErr = e.cause ?: e }
        }
    }
    val info = scanned.filter { it.contains("Session") || it.contains("Client") }.take(25).joinToString(", ") { it.removePrefix(PKG) }
    throw IllegalStateException("Oturum yok. taranan=${scanned.size} adaylar=[$info] hata=$lastErr")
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
