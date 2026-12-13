package dev.mitorrent

import java.net.HttpURLConnection
import java.net.URL

sealed interface Lookup {
    data class Ok(val input: String, val url: String, val isCode: Boolean) : Lookup
    data class Fail(val input: String, val reason: String, val helpUrl: String? = null) : Lookup
}

/**
 * Convierte lo que escribe el usuario en un enlace.
 *  - Código numérico (como en Downloader): se consulta aftv.news/<código> SIN seguir la
 *    redirección y se lee la cabecera Location, que es el destino real.
 *  - Dirección web: se muestra tal cual (añadiendo https:// si falta).
 * Nunca descarga ni abre nada: solo devuelve el enlace para que el usuario decida.
 */
object CodeResolver {
    private val codeRegex = Regex("^\\d{3,10}$")
    private val allowed = setOf("http", "https", "magnet")
    private val shortenerHosts = listOf("aftv.news", "aftvnews.com")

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

    private fun resolveCode(code: String): Lookup {
        val info = "https://go.aftvnews.com/$code+"   // ficha pública del código
        return try {
            var current = "https://aftv.news/$code"
            repeat(4) {   // por si el acortador encadena una redirección interna
                val c = URL(current).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 10_000; c.readTimeout = 10_000
                c.setRequestProperty("User-Agent", "Mitorrent/1.2")
                val rc = c.responseCode
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (rc == 404) return Lookup.Fail(code, "El código no existe.", info)
                if (rc !in 300..399 || loc.isNullOrBlank())
                    return Lookup.Fail(code, "No pude leer el destino (respuesta $rc).", info)
                val next = URL(URL(current), loc).toString()
                val host = runCatching { URL(next).host }.getOrDefault("")
                if (shortenerHosts.none { host == it || host.endsWith(".$it") }) {
                    return if (scheme(next) in allowed) Lookup.Ok(code, next, true)
                    else Lookup.Fail(code, "El destino no es un enlace soportado.", info)
                }
                current = next
            }
            Lookup.Fail(code, "Demasiadas redirecciones.", info)
        } catch (e: Exception) {
            Lookup.Fail(code, "Sin conexión o error de red: ${e.message}", info)
        }
    }
}
