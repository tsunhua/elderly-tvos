package com.elderlytv.data

import android.annotation.SuppressLint
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Legacy Android 5.x (API 21-22) TVs lack modern root CAs (e.g. ISRG Root X1 / GitHub Pages).
 * Apply a permissive trust manager for public IPTV playlists, HLS streams, and Bilibili media.
 */
object TlsCompat {
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    fun apply(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        return try {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, arrayOf<TrustManager>(tm), SecureRandom())
            builder.sslSocketFactory(sc.socketFactory, tm)
            builder.hostnameVerifier { _, _ -> true }
        } catch (_: Exception) {
            builder
        }
    }
}
