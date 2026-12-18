package dev.afina.modules.curiosity

import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class LabHttpResponse(val status: Int, val body: String)

/** HTTPS client for the isolated home executor control plane. Certificates are pinned by SHA-256. */
object LabExecutorClient {
    private fun normalizePin(raw: String): String =
        raw.trim().lowercase().replace(":", "").replace(" ", "")

    private fun sha256(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

    private fun pinnedContext(pin: String): SSLContext {
        val expected = normalizePin(pin)
        require(expected.matches(Regex("[0-9a-f]{64}"))) { "invalid_cert_pin" }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw java.security.cert.CertificateException("client certs not used")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw java.security.cert.CertificateException("no_certificate")
                if (sha256(leaf) != expected) throw java.security.cert.CertificateException("cert_pin_mismatch")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(tm), java.security.SecureRandom())
        return ctx
    }

    fun request(
        baseUrl: String, token: String, certPin: String, method: String, path: String,
        body: String? = null, timeoutMs: Int = 15_000,
    ): LabHttpResponse {
        val base = baseUrl.trim().trimEnd('/')
        require(base.startsWith("https://")) { "executor_https_required" }
        require(token.isNotBlank()) { "executor_token_required" }
        val url = URL(base + path)
        require(url.protocol == "https") { "executor_https_required" }
        val conn = url.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        if (conn is HttpsURLConnection) {
            conn.sslSocketFactory = pinnedContext(certPin).socketFactory
            conn.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        }
        conn.requestMethod = method
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept", "application/json")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        conn.disconnect()
        return LabHttpResponse(code, text)
    }
}
