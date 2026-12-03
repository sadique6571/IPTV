package com.sadique.iptv

import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

internal object Tamasha {
    private const val api = "https://web.jazztv.pk/alpha/api_gateway/v6/"
    private const val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36"
    private var guestToken: String? = null

    private fun post(endpoint: String, type: String, body: String, token: String? = null): Pair<Int, JSONObject> {
        val connection = URL(api + endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", type)
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            connection.outputStream.use { it.write(body.toByteArray()) }
            val status = connection.responseCode
            val data = if (status in 200..299) connection.inputStream.bufferedReader().use { JSONObject(it.readText()) } else JSONObject()
            return status to data
        } finally { connection.disconnect() }
    }

    @Synchronized private fun token(expired: String? = null): String {
        guestToken?.takeIf { it != expired }?.let { return it }
        val (status, data) = post("auth/login", "application/json", JSONObject()
            .put("state", "S29Pb3Q3eTl4dnUxRk5HME9sa0dXdVh0QjZmNXpoRDBAd2ViLmNvbQ==").put("city", "S29Pb3Q3eTl4dnUxRk5HME9sa0dXdVh0QjZmNXpoRDA").toString())
        check(status == 200)
        return data.getString("token").also { check(it.isNotBlank()); guestToken = it }
    }

    private fun authorizedPost(endpoint: String, type: String, body: String): JSONObject {
        val firstToken = token()
        val first = post(endpoint, type, body, firstToken)
        val result = if (first.first == 401) post(endpoint, type, body, token(firstToken)) else first
        check(result.first == 200) { "Tamasha HTTP ${result.first}" }
        return result.second
    }

    private fun decrypt(envelope: JSONObject): JSONObject {
        val hex = envelope.getString("eData")
        require(hex.length % 2 == 0 && hex.isNotBlank())
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec("pplfe775xvye8j81elpo9b14d9c09098".toByteArray(), "AES"),
            IvParameterSpec("fpmjlrbhpljoennm".toByteArray()),
        )
        val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return JSONObject(String(cipher.doFinal(bytes), Charsets.UTF_8))
    }

    private fun collectUrls(node: Any?, urls: MutableList<String>) {
        when (node) {
            is JSONObject -> node.keys().forEach { collectUrls(node.opt(it), urls) }
            is JSONArray -> for (i in 0 until node.length()) collectUrls(node.opt(i), urls)
            is String -> if (node.startsWith("https://") && ".m3u8" in node) urls.add(node)
        }
    }

    fun resolve(slug: String): String {
        require(slug.matches(Regex("[A-Za-z0-9-]+")))
        val boundary = UUID.randomUUID().toString()
        val fields = mapOf("slug" to slug, "type" to "channel", "phone_details" to ua, "user_id" to "")
        val body = fields.entries.joinToString("") { (key, value) ->
            "--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n"
        } + "--$boundary--\r\n"
        val envelope = authorizedPost("web/get-channel-url", "multipart/form-data; boundary=$boundary", body)
        val payload = decrypt(envelope)
        check(payload.optString("status").equals("SUCCESS", ignoreCase = true))
        val urls = mutableListOf<String>()
        collectUrls(payload, urls)
        return urls.firstOrNull { "wmsAuthSign" in it } ?: urls.first()
    }

    /** Fetches Tamasha's channel-logo map without blocking the catalog UI. */
    fun fetchChannelLogos(): Map<String, String> {
        val envelope = authorizedPost("web/all-channels", "application/json", "{}")
        val payload = if (envelope.has("eData")) decrypt(envelope) else envelope
        val nested = payload.optJSONObject("data") ?: payload
        val rows = payload.optJSONArray("channels") ?: nested.optJSONArray("channels") ?: return emptyMap()
        val logos = LinkedHashMap<String, String>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val slug = row.optString("channelSlug").ifBlank { row.optString("slug") }
            if (slug.isBlank()) continue
            val address = sequenceOf("logo", "thumbnail", "poster")
                .map { row.optString(it).trim() }
                .firstOrNull { it.startsWith("https://") || it.startsWith("http://") }
                ?: continue
            logos[slug] = address
        }
        return logos
    }
}
