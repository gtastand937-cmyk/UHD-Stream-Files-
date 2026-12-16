package com.moviebox.app.providers

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Playback-only MovieBox Pro adapter. It deliberately does not expose MovieBox catalogue
 * endpoints to the UI: the UHD Stream catalogue remains the source of titles and metadata.
 * It uses the ordinary play-info endpoint and does not request VIP mirrors or bypass responses.
 */
object MovieBoxProClient {
    private val hosts = listOf(
        "https://api6.aoneroom.com",
        "https://api5.aoneroom.com",
        "https://api.inmoviebox.com"
    )
    private const val PREFIX = "/wefeed-mobile-bff"
    private const val UA = "MovieBox/4.0.04 (Android 14; Pixel 6)"
    private val http = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    @Volatile private var token: String = ""
    private val deviceId: String = java.util.UUID.randomUUID().toString().replace("-", "")
    @Volatile private var userId: String = ""
    @Volatile private var activeHost = 0

    private fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun clientToken(): String {
        val ts = System.currentTimeMillis().toString()
        return "$ts,${md5(ts.reversed().toByteArray())}"
    }

    private fun signature(method: String, pathAndQuery: String, body: String, timestamp: String): String {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val bodyHash = if (bodyBytes.isEmpty()) "" else md5(bodyBytes.copyOfRange(0, minOf(bodyBytes.size, 102400)))
        val length = if (bodyBytes.isEmpty()) "" else bodyBytes.size.toString()
        val canonical = listOf(method.uppercase(), "application/json", "application/json;charset=UTF-8", length,
            timestamp, bodyHash, pathAndQuery).joinToString("\n")
        // Signing key is the public protocol constant documented by the referenced project.
        val key = Base64.decode("76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O", Base64.DEFAULT)
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key, "HmacMD5"))
        val digest = Base64.encodeToString(mac.doFinal(canonical.toByteArray()), Base64.NO_WRAP)
        return "$timestamp|2|$digest"
    }

    private fun ensureGuest() {
        if (token.isNotBlank()) return
        val result = request("POST", "$PREFIX/user-api/visitor-login", JSONObject().put("deviceId", deviceId).put("device_id", deviceId))
        val data = result.optJSONObject("data") ?: JSONObject()
        val fresh = data.optString("token")
        if (result.optInt("code", -1) != 0 || fresh.isBlank()) {
            error(result.optString("msg").ifBlank { "MovieBox Pro guest session unavailable" })
        }
        token = fresh
        userId = data.optString("userId", data.optString("uid"))
    }

    @Synchronized
    private fun request(method: String, endpoint: String, payload: JSONObject? = null, params: Map<String, String> = emptyMap()): JSONObject {
        var last: Throwable? = null
        for (offset in hosts.indices) {
            val index = (activeHost + offset) % hosts.size
            val base = hosts[index].toHttpUrl()
            val query = (params + ("host" to base.host)).toSortedMap()
            val urlBuilder = base.newBuilder().addPathSegments(endpoint.trimStart('/'))
            query.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val url = urlBuilder.build()
            val body = payload?.toString().orEmpty()
            val ts = System.currentTimeMillis().toString()
            val canonicalQuery = query.entries.joinToString("&") { "${it.key}=${it.value}" }
            val pathAndQuery = url.encodedPath + if (canonicalQuery.isNotEmpty()) "?$canonicalQuery" else ""
            val headers = okhttp3.Headers.Builder()
                .add("User-Agent", UA)
                .add("Accept", "application/json")
                .add("Content-Type", "application/json;charset=UTF-8")
                .add("X-M-Version", "4.0.04")
                .add("X-Sign-Version", "2.0")
                .add("X-Client-Token", clientToken())
                .add("X-Client-Status", "0")
                .add("X-Play-Mode", "2")
                .add("X-Client-Info", "{\"package_name\":\"com.community.oneroom\",\"version_name\":\"4.0.04.1127.03\",\"version_code\":50020140,\"os\":\"android\",\"os_version\":\"14\",\"brand\":\"Android\",\"model\":\"UHD Stream\",\"device_id\":\"$deviceId\",\"system_language\":\"en\",\"region\":\"IN\",\"timezone\":\"Asia/Kolkata\",\"X-Play-Mode\":\"2\"}")
                .add("Referer", "${hosts[index]}/")
                .add("X-Timestamp", ts)
                .add("x-tr-signature", signature(method, pathAndQuery, body, ts))
            if (token.isNotBlank()) headers.add("Authorization", "Bearer $token")
            if (userId.isNotBlank()) headers.add("x-user-id", userId)
            val requestBody = if (method == "POST") body.toRequestBody("application/json;charset=UTF-8".toMediaType()) else null
            val req = Request.Builder().url(url).headers(headers.build())
                .method(method, requestBody).build()
            try {
                http.newCall(req).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IllegalStateException("MovieBox Pro HTTP ${response.code} ${raw.replace(Regex("\\s+"), " ").take(90)} @${hosts[index].substringAfter("://").substringBefore(".")} $endpoint")
                    response.header("x-user")?.let { h ->
                        try { JSONObject(h).let { token = it.optString("token", token); userId = it.optString("userId", userId) } } catch (_: Exception) {}
                    }
                    activeHost = index
                    return JSONObject(raw)
                }
            } catch (t: Throwable) { last = t }
        }
        throw IllegalStateException(last?.message ?: "MovieBox Pro servers unavailable")
    }

    private fun collectObjects(value: Any?, out: MutableList<JSONObject>) {
        when (value) {
            is JSONObject -> {
                if (value.has("subjectId") && (value.has("title") || value.has("name"))) out.add(value)
                val keys = value.keys(); while (keys.hasNext()) collectObjects(value.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until value.length()) collectObjects(value.opt(i), out)
        }
    }

    fun search(title: String, year: String, isTv: Int): JSONArray {
        require(title.isNotBlank()) { "Title is required" }
        ensureGuest()
        val body = JSONObject().put("keyword", title.trim()).put("type", 0).put("page", 1).put("pageSize", 20)
        val response = request("POST", "$PREFIX/subject-api/search", body)
        if (response.optInt("code", 0) != 0) error(response.optString("msg").ifBlank { "MovieBox Pro search failed" })
        val candidates = mutableListOf<JSONObject>()
        collectObjects(response.opt("data"), candidates)
        val out = JSONArray(); val seen = HashSet<String>()
        for (item in candidates) {
            val id = item.optString("subjectId"); val name = item.optString("title").ifBlank { item.optString("name") }
            if (id.isBlank() || name.isBlank() || !seen.add(id)) continue
            val type = item.optInt("subjectType", 1); val tv = type == 2
            if (isTv >= 0 && tv != (isTv == 1)) continue
            val gotYear = item.optString("releaseTime").ifBlank { item.optString("releaseDate") }.take(4)
            val a = year.take(4).toIntOrNull(); val b = gotYear.toIntOrNull()
            if (a != null && b != null && kotlin.math.abs(a - b) > 1) continue
            val cover = item.optJSONObject("cover")?.optString("url").orEmpty().ifBlank { item.optString("cover") }
            out.put(JSONObject().put("id", id).put("name", name).put("year", gotYear).put("isTv", tv)
                .put("poster", cover).put("langs", JSONArray().put(JSONObject().put("id", "").put("name", "Original"))))
            if (out.length() >= 5) break
        }
        return out
    }

    private fun durTag(sec: Long): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = (sec % 3600) / 60; val r = sec % 60
        return " · " + if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }

    fun streams(subjectId: String, season: Int, episode: Int): JSONObject {
        require(subjectId.isNotBlank()) { "MovieBox Pro subject ID is missing" }
        ensureGuest()
        val response = request("GET", "$PREFIX/subject-api/play-info/v2", params = buildMap {
            put("subjectId", subjectId); if (season > 0) put("se", season.toString()); if (episode > 0) put("ep", episode.toString())
        })
        if (response.optInt("code", 0) != 0) error(response.optString("msg").ifBlank { "MovieBox Pro playback lookup failed" })
        val data = response.optJSONObject("data") ?: JSONObject()
        val rawStreams = data.optJSONArray("streams") ?: data.optJSONArray("streamList") ?: JSONArray()
        val out = JSONArray(); val signCookie = data.optString("signCookie")
        for (i in 0 until rawStreams.length()) {
            val item = rawStreams.optJSONObject(i) ?: continue
            val url = item.optString("url").ifBlank { item.optString("playUrl") }
            if (!url.startsWith("https://") && !url.startsWith("http://")) continue
            val quality = item.optString("resolution").ifBlank { item.optString("quality").ifBlank { item.optString("displayResolution") } }
            val headers = JSONObject().put("User-Agent", "ExoPlayerLib/2.19.1")
            val streamCookie = item.optString("signCookie").ifBlank { signCookie }
            if (streamCookie.isNotBlank()) headers.put("Cookie", if (streamCookie.startsWith("signCookie=")) streamCookie else "signCookie=$streamCookie")
            val path = url.substringBefore('?').lowercase()
            val format = when { path.endsWith(".m3u8") -> "HLS"; path.endsWith(".mpd") -> "DASH"; else -> "MP4" }
            out.put(JSONObject().put("url", url).put("format", format).put("resolutions", quality.filter { it.isDigit() })
                .put("name", "MovieBox Pro ${quality.ifBlank { "Auto" }}${durTag(item.optLong("duration", 0L))}").put("headers", headers)
                .put("langs", "Original").put("size", item.optString("size")))
        }
        val subs = JSONArray(); val rawSubs = data.optJSONArray("subTitleList") ?: data.optJSONArray("subtitles") ?: JSONArray()
        for (i in 0 until rawSubs.length()) {
            val s = rawSubs.optJSONObject(i) ?: continue
            val url = s.optString("url"); if (url.isBlank()) continue
            val language = s.optString("language").ifBlank { s.optString("lanName").ifBlank { "Unknown" } }
            subs.put(JSONObject().put("url", url).put("lan", language).put("lanName", language))
        }
        if (out.length() == 0) error("MovieBox Pro returned no standard playable streams")
        return JSONObject().put("streams", out).put("subs", subs)
    }
}
