package dev.mitorrent

import java.net.HttpURLConnection
import java.net.URL

sealed interface Lookup {
    data class Ok(val input: String, val url: String, val isCode: Boolean) : Lookup
    data class Fail(val input: String, val reason: String, val helpUrl: String? = null) : Lookup
}

/**
 * Convierte lo que escribe el usuario en un enlace.
 *  - Código numérico (como en Downloader): primero se intenta la redirección de aftv.news/<código>
 *    (sin seguirla, leyendo la cabecera Location). Si no funciona, se lee la ficha pública
 *    go.aftvnews.com/<código>+ y se extrae el campo "Destination URL".
 *  - Dirección web: se muestra tal cual (añadiendo https:// si falta).
 * Nunca descarga ni abre nada: solo devuelve el enlace para que el usuario decida.
 */
object CodeResolver {
    private const val UA = "Mozilla/5.0 (Linux; Android 13) Mitorrent/1.5"
    private val codeRegex = Regex("^\\d{3,10}$")
    private val allowed = setOf("http", "https", "magnet")
    private val shortenerHosts = listOf("aftv.news", "aftvnews.com")

    private class Probe(val url: String?, val note: String, val notFound: Boolean = false)

    fun resolve(raw: String): Lookup {
        val text = raw.trim()
        val code = text.lowercase()
            .removePrefix("https://").removePrefix("http://")
            .removePrefix("go.aftvnews.com/").removePrefix("aftv.news/")
            .trimEnd('+', '/')
        if (codeRegex.matches(code)) return resolveCode(code)

        if (text.any { it.isWhitespace() }) return Lookup.Fail(text, "Escribe un código numérico o una dirección web.")
        val url = when {
            text.startsWith("magnet:", true) || text.contains("://") -> text
            text.contains('.') -> "https://$text"
            else -> return Lookup.Fail(text, "No parece un código ni una dirección web.")
        }
        return if (scheme(url) in allowed) Lookup.Ok(text, url, false)
        else Lookup.Fail(text, "Tipo de enlace no soportado.")
    }

    private fun scheme(url: String) = url.substringBefore(':', "").lowercase()

    private fun isShortener(url: String): Boolean {
        val host = runCatching { URL(url).host }.getOrDefault("")
        return shortenerHosts.any { host == it || host.endsWith(".$it") }
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 8_000
        c.readTimeout = 8_000
        c.setRequestProperty("User-Agent", UA)
        return c
    }

    private fun resolveCode(code: String): Lookup {
        val info = "https://go.aftvnews.com/$code+"
        val notes = mutableListOf<String>()
        val steps: List<() -> Probe> = listOf({ viaRedirect(code) }, { viaInfoPage(code) })
        for (step in steps) {
            val p = try { step() } catch (e: Exception) { Probe(null, e.javaClass.simpleName + ": " + (e.message ?: "")) }
            if (p.notFound) return Lookup.Fail(code, "El código no existe.", info)
            val url = p.url
            if (url != null) {
                return if (scheme(url) in allowed) Lookup.Ok(code, url, true)
                else Lookup.Fail(code, "El destino no es un enlace soportado: $url", info)
            }
            notes += p.note
        }
        return Lookup.Fail(code, "No pude obtener el destino (${notes.joinToString("; ")}).", info)
    }

    /** aftv.news/<código> -> cabecera Location (sin seguirla). */
    private fun viaRedirect(code: String): Probe {
        var current = "https://aftv.news/$code"
        repeat(3) {
            val c = open(current)
            val rc = c.responseCode
            val loc = c.getHeaderField("Location")
            c.disconnect()
            if (rc == 404) return Probe(null, "404", notFound = true)
            if (rc !in 300..399 || loc.isNullOrBlank()) return Probe(null, "redirección: respuesta $rc")
            val next = URL(URL(current), loc).toString()
            if (!isShortener(next)) return Probe(next, "")
            current = next
        }
        return Probe(null, "demasiadas redirecciones")
    }

    /** go.aftvnews.com/<código>+ -> primer enlace tras "Destination URL". */
    private fun viaInfoPage(code: String): Probe {
        val c = open("https://go.aftvnews.com/$code+")
        c.instanceFollowRedirects = true
        val rc = c.responseCode
        if (rc == 404) { c.disconnect(); return Probe(null, "404", notFound = true) }
        if (rc !in 200..299) { c.disconnect(); return Probe(null, "ficha: respuesta $rc") }
        val body = c.inputStream.bufferedReader().use { it.readText() }.take(300_000)
        val i = body.indexOf("Destination URL", ignoreCase = true)
        if (i < 0) return Probe(null, "ficha sin campo de destino")
        val link = Regex("https?://[^\\s\"'<>]+").findAll(body, i)
            .map { it.value.replace("&amp;", "&") }
            .firstOrNull { !isShortener(it) }
        return Probe(link, if (link == null) "ficha sin enlace" else "")
    }
}
