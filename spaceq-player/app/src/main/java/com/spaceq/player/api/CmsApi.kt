package com.spaceq.player.api

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.spaceq.player.BuildConfig
import com.spaceq.player.R
import com.spaceq.player.auth.Credential
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.Config
import com.spaceq.player.core.TrustedClock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Outcome of a CMS call, typed so callers can't confuse "offline" with "deleted". */
sealed class ApiResult {
    data class Ok(val body: JSONObject, val etag: String?) : ApiResult()
    object NotModified : ApiResult()
    /** Definitive: the CMS says this credential no longer exists. */
    data class Revoked(val reason: String) : ApiResult()
    /** Anything else: network down, timeout, 5xx. Keep the credential and retry. */
    data class Failed(val message: String) : ApiResult()
}

class CmsApi(private val context: Context) {
    val http: OkHttpClient = Http.client(context)
    private val json = "application/json; charset=utf-8".toMediaType()

    private fun url(path: String) = Config.baseUrl(context) + path

    fun register(screenW: Int, screenH: Int): ApiResult {
        val body = JSONObject()
            .put("appVersion", Config.appVersion)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            .put("screenWidth", screenW)
            .put("screenHeight", screenH)
        val req = Request.Builder().url(url("/api/player/register"))
            .post(body.toString().toRequestBody(json))
            .apply { if (BuildConfig.PLAYER_KEY.isNotBlank()) header("X-Player-Key", BuildConfig.PLAYER_KEY) }
            .build()
        return execute(req, revokable = false)
    }

    fun manifest(cred: Credential, etag: String?): ApiResult {
        val req = Request.Builder().url(url("/api/player/manifest")).get()
            .auth(cred)
            .apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }
            .build()
        return execute(req, revokable = true)
    }

    fun update(cred: Credential): ApiResult {
        val req = Request.Builder().url(url("/api/player/update")).get().auth(cred).build()
        return execute(req, revokable = false) // identity decisions are left to the manifest call
    }

    fun report(cred: Credential, body: JSONObject): ApiResult {
        val req = Request.Builder().url(url("/api/player/report"))
            .post(body.toString().toRequestBody(json))
            .auth(cred)
            .build()
        return execute(req, revokable = true)
    }

    private fun Request.Builder.auth(c: Credential) =
        header("Authorization", "Bearer ${c.token}").header("X-Device-Id", c.deviceId)

    private fun execute(req: Request, revokable: Boolean): ApiResult {
        val started = SystemClock.elapsedRealtime()
        return try {
            http.newCall(req).execute().use { res -> interpret(res, revokable, SystemClock.elapsedRealtime() - started) }
        } catch (t: Throwable) {
            ApiResult.Failed("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun interpret(res: Response, revokable: Boolean, rtt: Long): ApiResult {
        TrustedClock.update(context, res.header("X-Server-Time"), rtt)
        if (res.code == 304) return ApiResult.NotModified
        val text = res.body?.string().orEmpty()
        val body = try { JSONObject(text) } catch (_: Throwable) { null }
        val error = body?.optString("error").orEmpty()
        if (revokable && (
                (res.code == 410 && error == "DEVICE_REMOVED") ||
                (res.code == 401 && error == "INVALID_TOKEN") ||
                (res.code == 400 && error == "MALFORMED_CREDENTIAL"))) {
            return ApiResult.Revoked(error)
        }
        if (res.isSuccessful && body != null) return ApiResult.Ok(body, res.header("ETag"))
        return ApiResult.Failed("HTTP ${res.code} ${error.ifBlank { text.take(120) }}")
    }
}

/** One shared HTTP client. Old TVs (Android < 7) get the bundled root certificates too. */
object Http {
    @Volatile private var instance: OkHttpClient? = null

    fun client(context: Context): OkHttpClient = instance ?: synchronized(this) {
        instance ?: build(context.applicationContext).also { instance = it }
    }

    private fun build(c: Context): OkHttpClient {
        // Plain client (system DNS) used only to reach the secure-DNS servers by IP.
        // Short timeouts: on networks that block secure DNS we move on quickly.
        val bootstrap = base(c).connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
        return base(c).dns(SmartDns(c, bootstrap)).build()
    }

    private fun base(c: Context): OkHttpClient.Builder {
        val b = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        if (Build.VERSION.SDK_INT < 24) {
            try {
                val tm = CompositeTrustManager(systemTrustManager(), bundledTrustManager(c))
                val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
                b.sslSocketFactory(ssl.socketFactory, tm)
            } catch (t: Throwable) {
                AppLog.w("Bundled certificates unavailable, using system trust only", t)
            }
        }
        return b
    }

    private fun systemTrustManager(): X509TrustManager {
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(null as KeyStore?)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun bundledTrustManager(c: Context): X509TrustManager {
        val cf = CertificateFactory.getInstance("X.509")
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val roots = intArrayOf(R.raw.isrg_root_x1, R.raw.gts_root_r1, R.raw.gts_root_r4,
            R.raw.digicert_global_root_g2, R.raw.usertrust_rsa_certification_authority)
        roots.forEachIndexed { i, id ->
            c.resources.openRawResource(id).use { ks.setCertificateEntry("root$i", cf.generateCertificate(it)) }
        }
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(ks)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private class CompositeTrustManager(
        private val primary: X509TrustManager,
        private val extra: X509TrustManager,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            primary.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                primary.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                extra.checkServerTrusted(chain, authType)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = primary.acceptedIssuers + extra.acceptedIssuers
    }
}
