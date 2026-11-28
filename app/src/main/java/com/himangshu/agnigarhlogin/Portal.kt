package com.himangshu.agnigarhlogin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.io.IOException
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Talks to the Agnigarh (FortiGate) captive portal.
 * All traffic is sent over the Wi-Fi network explicitly, so it works even when
 * Android has switched to mobile data because Wi-Fi "has no internet".
 */
class Portal(private val ctx: Context, private val cfg: Config) {

    enum class Result { OK, ALREADY, BADCREDS, ERROR, NOWIFI }

    var keepaliveUrl: String? = null
    var lastRefresh = 0L            // System.currentTimeMillis() of last login/refresh
    @Volatile var lastError = ""   // short reason shown in the app when something fails

    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)

    private class Resp(val code: Int, val url: String, val text: String) {
        val ok get() = code in 200..399
    }

    class Form(val action: String, val inputs: List<Map<String, String>>)

    fun wifiNetwork(): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private fun request(
        url: String,
        post: Map<String, String>? = null,
        follow: Boolean = true,
        timeoutMs: Int = 10_000
    ): Resp {
        var current = url
        var body = post
        var hops = 0
        while (true) {
            val net = wifiNetwork() ?: throw IOException("Not connected to Wi-Fi")
            val conn = net.openConnection(URL(current)) as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", UA)
                if (conn is HttpsURLConnection && !cfg.verifySsl && conn.url.host.endsWith("iitg.ac.in")) {
                    conn.sslSocketFactory = trustAll.socketFactory
                    conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
                }
                val uri = URI(current)
                cookies.get(uri, emptyMap()).forEach { (k, vs) -> vs.forEach { conn.addRequestProperty(k, it) } }
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    conn.outputStream.use { it.write(encode(body!!).toByteArray()) }
                }
                val code = conn.responseCode
                val headers = conn.headerFields.filterKeys { it != null }.mapKeys { it.key!! }
                cookies.put(uri, headers)
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                val loc = conn.getHeaderField("Location")
                if (follow && code in 300..399 && loc != null && hops < 8) {
                    current = URL(URL(current), loc).toString()
                    body = null
                    hops++
                    continue
                }
                return Resp(code, current, text)
            } finally {
                conn.disconnect()
            }
        }
    }

    fun online(): Boolean = try {
        request(CHECK_URL, follow = false, timeoutMs = 8_000).code == 204
    } catch (e: Exception) {
        false
    }

    private fun redirectTarget(html: String): String? =
        REDIRECT.find(html)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }

    private fun getLoginPage(): Pair<String, Form>? {
        val reasons = mutableListOf<String>()
        for (url in PROBE_URLS + cfg.portalUrl) {
            var r = try { request(url) } catch (e: Exception) {
                Log.i(TAG, "Fetch $url failed: $e")
                reasons += "${URL(url).host}: ${e.javaClass.simpleName} ${e.message ?: ""}".trim()
                continue
            }
            // Follow up to 3 JavaScript / meta-refresh redirects (FortiGate uses these)
            var hops = 0
            while (findLoginForm(r.text) == null && hops < 3) {
                val t = redirectTarget(r.text) ?: break
                r = try { request(URL(URL(r.url), t).toString()) } catch (e: Exception) {
                    reasons += "${URL(url).host} → redirect: ${e.javaClass.simpleName}"; break
                }
                hops++
            }
            findLoginForm(r.text)?.let { return r.url to it }
            reasons += "${URL(url).host}: HTTP ${r.code}, no login form"
        }
        lastError = reasons.lastOrNull() ?: "unknown"
        Log.w(TAG, "Login page not found: $reasons")
        return null
    }

    fun login(): Result {
        if (wifiNetwork() == null) return Result.NOWIFI
        val page = getLoginPage()
        if (page == null) {
            // No login page but internet works = already logged in (e.g. from a browser).
            if (online()) {
                keepaliveUrl = null
                lastRefresh = System.currentTimeMillis()
                return Result.ALREADY
            }
            return Result.ERROR
        }
        val (pageUrl, form) = page
        val data = LinkedHashMap<String, String>()
        for (i in form.inputs) {
            val name = i["name"] ?: continue
            val type = (i["type"] ?: "text").lowercase()
            when {
                type == "password" -> data[name] = cfg.password
                type == "text" || type == "email" || name.lowercase() in setOf("username", "user") ->
                    data[name] = cfg.username
                type == "hidden" || type == "submit" -> data[name] = i["value"] ?: ""
            }
        }
        val action = URL(URL(pageUrl), form.action.ifEmpty { pageUrl }).toString()
        val r = try { request(action, post = data, timeoutMs = 15_000) } catch (e: Exception) {
            Log.w(TAG, "Login POST failed: $e")
            lastError = "login submit: ${e.javaClass.simpleName} ${e.message ?: ""}".trim()
            return Result.ERROR
        }
        val m = KEEPALIVE.find(r.text) ?: KEEPALIVE.find(r.url)
        if (m != null) {
            keepaliveUrl = m.groupValues[1]
            lastRefresh = System.currentTimeMillis()
            return Result.OK
        }
        if (BAD.containsMatchIn(r.text) && findLoginForm(r.text) != null) return Result.BADCREDS
        if (online()) {
            keepaliveUrl = null
            lastRefresh = System.currentTimeMillis()
            return Result.OK
        }
        lastError = "portal answered HTTP ${r.code} without a session token"
        return Result.ERROR
    }

    fun refresh(): Boolean {
        val ka = keepaliveUrl ?: return login().let { it == Result.OK || it == Result.ALREADY }
        try {
            val r = request(ka)
            if (r.ok && findLoginForm(r.text) == null) {
                lastRefresh = System.currentTimeMillis()
                return true
            }
        } catch (e: Exception) {
            Log.i(TAG, "Keepalive failed: $e")
        }
        return login().let { it == Result.OK || it == Result.ALREADY }
    }

    /** FortiGate logout uses the same token as keepalive, at /logout?<token>. */
    fun logout(): Boolean {
        var ok = false
        keepaliveUrl?.let {
            ok = try { request(it.replace("/keepalive?", "/logout?")).ok } catch (e: Exception) { false }
        }
        keepaliveUrl = null
        lastRefresh = 0L
        return ok
    }

    companion object {
        private const val TAG = "AgnigarhPortal"
        const val CHECK_URL = "http://connectivitycheck.gstatic.com/generate_204"
        /** Plain-http pages the firewall intercepts and redirects to the login page. */
        private val PROBE_URLS = listOf(
            CHECK_URL,
            "http://www.msftconnecttest.com/redirect",
            "http://neverssl.com/"
        )
        private const val UA = "Mozilla/5.0 (Linux; Android) AgnigarhLogin"

        private val KEEPALIVE = Regex("""(https?://[^"'\s<>]+/keepalive\?[^"'\s<>]*)""", RegexOption.IGNORE_CASE)
        private val REDIRECT = Regex(
            """(?:window\.|document\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']""" +
                """|location\.replace\(\s*["']([^"']+)["']""" +
                """|http-equiv=["']?refresh["']?[^>]*?url=['"]?([^"'>\s]+)""",
            RegexOption.IGNORE_CASE
        )
        private val BAD = Regex("fail|invalid|incorrect", RegexOption.IGNORE_CASE)
        private val FORM_RE = Regex(
            """<form\b([^>]*)>(.*?)(?:</form>|$)""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val INPUT_RE = Regex("""<input\b([^>]*)>""", RegexOption.IGNORE_CASE)
        private val ATTR_RE = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")

        private fun attrs(s: String): Map<String, String> =
            ATTR_RE.findAll(s).associate { m ->
                val v = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
                m.groupValues[1].lowercase() to v.replace("&amp;", "&").replace("&quot;", "\"")
            }

        fun findLoginForm(html: String): Form? {
            for (m in FORM_RE.findAll(html)) {
                val inputs = INPUT_RE.findAll(m.groupValues[2]).map { attrs(it.groupValues[1]) }.toList()
                if (inputs.any { it["type"]?.lowercase() == "password" }) {
                    return Form(attrs(m.groupValues[1])["action"] ?: "", inputs)
                }
            }
            return null
        }

        private fun encode(m: Map<String, String>) = m.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }

        /** Used only for *.iitg.ac.in when "Verify SSL" is off (portal certificate issues). */
        private val trustAll: SSLContext by lazy {
            SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                }), SecureRandom())
            }
        }
    }
}
