package co.mcpos.android

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal class RelayFailure(val status: Int) : Exception("Relay request failed ($status)")
internal class Relay {
    private val base = "https://kvwwabuqydwsbhlcqxwz.supabase.co/functions/v1/"
    private val channel by lazy { ClaimChannel() }
    val connected get()=channel.connected
    fun stopClaims()=channel.close()
    fun claim(token:String):JSONObject {
        val request=okhttp3.Request.Builder().url(base+"device-poll")
            .header("apikey",BuildConfig.SUPABASE_PUBLIC_KEY)
            .header("Authorization","Bearer "+token).build()
        return JSONObject(channel.claim(request){call("device-poll",token=token).toString()})
    }
    fun call(endpoint: String, body: JSONObject = JSONObject(), token: String? = null): JSONObject {
        require(endpoint in setOf("android-pairing-complete","device-heartbeat","device-poll","device-result"))
        check(BuildConfig.SUPABASE_PUBLIC_KEY.isNotEmpty()) { "Build is missing public configuration." }
        val conn = URL(base + endpoint).openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "POST"; conn.connectTimeout = 8000; conn.readTimeout = 8000
            conn.instanceFollowRedirects = false; conn.doOutput = true
            conn.setRequestProperty("apikey",BuildConfig.SUPABASE_PUBLIC_KEY)
            conn.setRequestProperty("Content-Type","application/json")
            token?.let { conn.setRequestProperty("Authorization","Bearer " + it) }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            if (status !in 200..299) throw RelayFailure(status)
            val bytes = conn.inputStream.use { input -> 
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(4096)
                while (true) { val n = input.read(buf); if (n < 0) break; check(out.size()+n <= 262144); out.write(buf,0,n) }
                out.toByteArray()
            }
            return JSONObject(String(bytes,Charsets.UTF_8))
        } finally { conn.disconnect() }
    }
    fun pair(code: String): DeviceCredential {
        val response = call("android-pairing-complete",JSONObject().put("code",code).put("platform","android"))
        check(response.optString("platform") == "android") { "Android pairing is not enabled on this server." }
        val id = response.getString("device_id"); val token = response.getString("token")
        require(runCatching { java.util.UUID.fromString(id) }.isSuccess && token.matches(Regex("[A-Za-z0-9_-]{43}")))
        return DeviceCredential(id,token)
    }
}
