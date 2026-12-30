package com.lemonai.hub

import android.content.Context
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * The computer of the user that does the heavy video work (the program in the folder pc/). It has a
 * certificate of its own. The one that was seen at pairing is the only one that is accepted later.
 * All calls block, so they belong on a background thread.
 */
class PcLink(context: Context) {

    class Trouble(message: String) : IOException(message)

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private var addresses: List<String>
        get() = prefs.getString("addresses", "").orEmpty().split(' ').filter { it.isNotEmpty() }
        set(v) = prefs.edit().putString("addresses", v.distinct().take(4).joinToString(" ")).apply()

    private val token get() = prefs.getString("token", "").orEmpty()
    private var pin = prefs.getString("pin", "").orEmpty()

    val name get() = prefs.getString("name", "").orEmpty()

    var speed: Double
        get() = prefs.getString("voice_speed", null)?.toDoubleOrNull()?.takeIf { it in SPEEDS } ?: 1.2
        set(v) = prefs.edit().putString("voice_speed", v.toString()).apply()
    val isPaired get() = token.isNotEmpty() && pin.isNotEmpty()

    /** [address] is what the window of the PC shows, such as 192.168.0.5, and [code] its six digits. */
    fun pair(address: String, code: String): String {
        val host = address.trim().removePrefix("https://").trimEnd('/')
        if (!Regex("[A-Za-z0-9.-]+(:\\d{1,5})?").matches(host)) throw Trouble("This is not an address. Type it as the PC shows it, such as 192.168.0.5.")
        val before = pin
        pin = ""
        try {
            val answer = json(open(host, "POST", "/pair"), JSONObject().put("code", code.trim()))
            val token = answer.optString("token")
            if (token.isEmpty() || pin.isEmpty()) throw Trouble("The PC did not answer as expected.")
            prefs.edit().putString("token", token).putString("pin", pin).putString("name", answer.optString("name")).apply()
            addresses = listOf(host)
            // The other addresses of the PC, for example the one that works away from home.
            runCatching { status() }
            return answer.optString("name")
        } catch (e: IOException) {
            pin = before
            throw e
        }
    }

    fun forget() {
        prefs.edit().clear().apply()
        pin = ""
    }

    fun status(): JSONObject = call("GET", "/status").also { s ->
        val more = s.optJSONArray("addresses")
        if (more != null) addresses = addresses + (0 until more.length()).map { more.optString(it) }.filter { it.isNotEmpty() }
    }

    fun call(method: String, path: String, body: JSONObject? = null): JSONObject = reach { json(open(it, method, path), body) }

    fun download(path: String, target: File) {
        reach { host ->
            val c = open(host, "GET", path)
            if (c.responseCode !in 200..299) fail(c)
            c.inputStream.use { from -> target.outputStream().use { from.copyTo(it) } }
        }
    }

    /** Gives [use] the content and its length. */
    fun <T> read(path: String, use: (InputStream, Long) -> T): T = reach { host ->
        val c = open(host, "GET", path)
        if (c.responseCode !in 200..299) fail(c)
        c.inputStream.use { use(it, c.contentLengthLong) }
    }

    fun upload(path: String, length: Long, source: () -> InputStream) {
        // A second try would read the file again, so the address is checked first.
        status()
        val c = open(addresses.first(), "PUT", path)
        c.doOutput = true
        c.setFixedLengthStreamingMode(length)
        c.setRequestProperty("Content-Type", "application/octet-stream")
        source().use { from -> c.outputStream.use { from.copyTo(it, 256 * 1024) } }
        if (c.responseCode !in 200..299) fail(c)
        c.inputStream.close()
    }

    /** Tries the address that worked last, then the others. */
    private fun <T> reach(work: (String) -> T): T {
        val known = addresses
        for (host in known) {
            try {
                val result = work(host)
                if (host != known.first()) addresses = listOf(host) + known
                return result
            } catch (e: Trouble) {
                throw e
            } catch (_: IOException) {
                // The next address.
            }
        }
        throw Trouble("The PC cannot be reached. Is it on, not asleep, and is the LimeAI PC window open?")
    }

    private fun json(c: HttpsURLConnection, body: JSONObject?): JSONObject {
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        if (c.responseCode !in 200..299) fail(c)
        return try {
            JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } catch (_: JSONException) {
            throw Trouble("The PC did not answer as expected.")
        }
    }

    private fun fail(c: HttpsURLConnection): Nothing {
        val said = runCatching { JSONObject(c.errorStream.bufferedReader().use { it.readText() }).optString("error") }.getOrNull()
        throw Trouble(said?.takeIf { it.isNotEmpty() } ?: "The PC answered with an error (${c.responseCode}).")
    }

    private fun open(host: String, method: String, path: String): HttpsURLConnection {
        val full = if (':' in host) host else "$host:$PORT"
        val c = URL("https://$full$path").openConnection() as HttpsURLConnection
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val seen = print(chain.firstOrNull() ?: throw CertificateException())
                if (pin.isEmpty()) pin = seen else if (seen != pin) throw CertificateException("Another computer answers at this address.")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
        // The certificate names no address. It has to be the one of the pairing, which is stricter.
        c.hostnameVerifier = HostnameVerifier { _, session ->
            runCatching { print(session.peerCertificates[0] as X509Certificate) == pin }.getOrDefault(false)
        }
        c.requestMethod = method
        c.instanceFollowRedirects = false
        c.connectTimeout = 5_000
        c.readTimeout = 60_000
        if (token.isNotEmpty() && path != "/pair") c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun print(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

    companion object {
        const val PREFS = "limeai_pc"
        /** The version of the program on the PC that this app needs. */
        const val NEEDED = 7
        /** How much faster than normal the narrator talks. */
        val SPEEDS = listOf(1.0, 1.1, 1.2, 1.3, 1.4, 1.5, 1.6)
        private const val PORT = 8765
    }
}
