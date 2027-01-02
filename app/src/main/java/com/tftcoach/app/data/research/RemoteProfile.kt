package com.tftcoach.app.data.research

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The token is deliberately excluded from debug strings and encrypted at rest. */
data class RemoteProfile(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val host: String,
    val port: Int,
    val token: String,
    val tls: Boolean = true,
    val certificateSha256: String = ""
) {
    fun endpoint(): HttpUrl {
        require(label.isNotBlank() && label.length <= 64) { "Tên server không hợp lệ" }
        require(port in 1..65535) { "Port không hợp lệ" }
        require(host.isNotBlank() && host.length <= 253 &&
            host.none { it.isWhitespace() || it in "/?#@\\%" }) { "Chỉ nhập IP hoặc hostname" }
        require(token.length in 32..256 && token.all {
            it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_'
        }) { "Token cần 32–256 ký tự URL-safe" }
        // Cleartext is only permitted on loopback (e.g. an SSH tunnel), NEVER the LAN/Internet.
        require(tls || host.lowercase() in setOf("localhost", "127.0.0.1")) {
            "Kết nối máy khác bắt buộc HTTPS"
        }
        require(certificateSha256.isBlank() || (tls &&
            normalizedFingerprint().matches(Regex("[0-9a-f]{64}")))) { "SHA-256 chứng chỉ không hợp lệ" }
        return HttpUrl.Builder().scheme(if (tls) "https" else "http").host(host)
            .port(port).build()
    }

    fun normalizedFingerprint(): String = certificateSha256.replace(":", "").trim().lowercase()

    override fun toString(): String = "RemoteProfile(id=$id, label=$label, host=$host, port=$port)"

    internal fun encode(): JSONObject = JSONObject().put("id", id).put("label", label)
        .put("host", host).put("port", port).put("token", token).put("tls", tls)
        .put("certificate_sha256", normalizedFingerprint())

    companion object {
        internal fun decode(value: JSONObject) = RemoteProfile(
            id = value.getString("id"), label = value.getString("label"),
            host = value.getString("host"), port = value.getInt("port"),
            token = value.getString("token"), tls = value.optBoolean("tls", true),
            certificateSha256 = value.optString("certificate_sha256")
        ).also { it.endpoint() }
    }
}

data class SavedRemoteProfiles(val profiles: List<RemoteProfile>, val activeId: String?)

/** Separate Android Keystore-bound preference file; never downgrades to plaintext. */
class RemoteProfileStore(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context.applicationContext,
        "research_remote_encrypted",
        MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun read(): SavedRemoteProfiles {
        val array = JSONArray(prefs.getString("profiles", "[]") ?: "[]")
        val profiles = (0 until array.length()).map { RemoteProfile.decode(array.getJSONObject(it)) }
        val active = prefs.getString("active", null)?.takeIf { id -> profiles.any { it.id == id } }
        return SavedRemoteProfiles(profiles, active)
    }

    fun write(value: SavedRemoteProfiles) {
        require(value.profiles.size <= 20) { "Tối đa 20 server" }
        value.profiles.forEach { it.endpoint() }
        val array = JSONArray()
        value.profiles.forEach { array.put(it.encode()) }
        check(prefs.edit().putString("profiles", array.toString()).putString("active", value.activeId).commit()) {
            "Không lưu được cấu hình mã hóa"
        }
    }
}
