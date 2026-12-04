package com.ogadassi.parkingmessenger.net

import android.content.Context
import com.ogadassi.parkingmessenger.data.Store
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Talks to the Parking Messenger PC service (its own ngrok address, X-API-Key like the AC server). */
class ServerClient(private val baseUrl: String, private val apiKey: String) {

    /** The server answered, but with an error (wrong key, WhatsApp not linked…). Not worth retrying blindly. */
    class ServerError(message: String, val status: Int) : Exception(message)

    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()

        fun from(ctx: Context): ServerClient? {
            val s = Store.settings(Store.read(ctx))
            val url = normalizeUrl(s.optString("serverUrl"))
            val key = s.optString("apiKey")
            return if (url.isEmpty() || key.isEmpty()) null else ServerClient(url, key)
        }

        fun normalizeUrl(raw: String): String {
            var u = raw.trim().trimEnd('/')
            if (u.isEmpty()) return ""
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u
        }
    }

    fun status(): JSONObject = call("GET", "/status", null)
    fun link(phone: String): JSONObject = call("POST", "/link", JSONObject().put("phone", phone))
    fun unlink(): JSONObject = call("POST", "/unlink", JSONObject())
    fun send(body: JSONObject): JSONObject = call("POST", "/send", body)

    @Throws(IOException::class, ServerError::class)
    private fun call(method: String, path: String, body: JSONObject?): JSONObject {
        val req = Request.Builder()
            .url(baseUrl + path)
            .header("X-API-Key", apiKey)
            .header("ngrok-skip-browser-warning", "1")
            .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (json == null) {
                // ngrok's own error pages are HTML: the PC or its tunnel is down
                throw IOException(if (res.code == 404 || res.code >= 500) "PC server is offline" else "Unexpected reply (${res.code})")
            }
            if (!res.isSuccessful) throw ServerError(json.optString("error", "Error ${res.code}"), res.code)
            return json
        }
    }
}
