package com.moviebox.app.providers

import android.util.Base64
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Native Kotlin port of the "Moviebox-API" (FastAPI) engine:
 *  - signed mobile API on api3.aoneroom.com (search / details / play-info / captions)
 *  - guest bearer token bootstrapped from the x-user response header
 *  - web CDN play endpoints (MP4 + DASH) tried across several mirror domains
 *
 * Output uses the same shapes as the other providers so the existing player,
 * quality dialog and download sheet work unchanged.
 */
object MovieBoxApiClient {
    private const val SECRET_OUTER_B64 = "NzZpUmwwN3MweFNOOWpxbUVXQXQ3OUVCSlp1bElRSXNWNjRGWnIyTw=="
    private const val MODERN_UA =
        "com.community.mbox.in/50020140 (Linux; U; Android 14; en_IN; Pixel 8; Build/UD1A.230803.041; Cronet/145.0.7582.0)"
    private const val WEB_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/154.0.0.0 Mobile Safari/537.36"
    private const val NATIVE_BASE = "https://api3.aoneroom.com"
    private const val BOOTSTRAP_PATH =
        "/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1"
    private val BOOTSTRAP_HOSTS = listOf(
        "https://api3.aoneroom.com", "https://api6.aoneroom.com",
        "https://api5.aoneroom.com", "https://apig.inmoviebox.com"
    )
    private const val ACCEPT = "application/json"
    private const val CONTENT_TYPE = "application/json"
    private const val WEB_BUDGET_MS = 20_000L

    private val WEB_DOMAINS = listOf(
        "https://123moviesfree.club",
        "https://movie-box.co",
        "https://movieboxonline.net",
        "https://sflix.film",
        "https://h5-api.aoneroom.com",
        "https://netnaija.film",
        "https://movieboxhd.net"
    )

    private val http = OkHttpClient.Builder()
        .dns(AppDohDns) // some ISPs answer these hosts with a bogus proxy IP (HTTP 407); resolve via DoH
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fastHttp = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(7, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()

    private val webHttp = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val deviceId: String = ByteArray(16).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
    @Volatile private var token: String = ""

    // ---------- crypto helpers ----------

    private fun b64(s: String): ByteArray {
        var t = s.replace('-', '+').replace('_', '/')
        t += "=".repeat((4 - t.length % 4) % 4)
        return Base64.decode(t, Base64.DEFAULT)
    }

    private val secret: ByteArray by lazy { b64(String(b64(SECRET_OUTER_B64), Charsets.UTF_8)) }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun clientToken(ts: Long): String {
        val s = ts.toString()
        return "$s,${md5Hex(s.reversed().toByteArray())}"
    }

    private fun clientInfo(): String = JSONObject()
        .put("package_name", "com.community.mbox.in").put("version_name", "4.0.04.1127.03")
        .put("version_code", 50020140).put("os", "android").put("os_version", "14")
        .put("device_id", deviceId).put("install_store", "official")
        .put("gaid", "1b2212c1-dadf-43c3-a0c8-bd6ce48ae22d").put("brand", "Google").put("model", "Pixel 8")
        .put("system_language", "en").put("net", "NETWORK_WIFI").put("region", "IN")
        .put("timezone", "Asia/Calcutta").put("sp_code", "").toString()

    private fun canonical(method: String, url: String, body: String?, ts: Long): String {
        val rest = url.substringAfter("://").substringAfter('/', "")
        val path = "/" + rest.substringBefore('?')
        val query = rest.substringAfter('?', "")
        val canonicalUrl = if (query.isNotEmpty()) {
            val pairs = query.split("&").filter { it.isNotEmpty() }.map {
                it.substringBefore('=') to it.substringAfter('=', "")
            }.sortedBy { it.first }
            path + "?" + pairs.joinToString("&") { "${it.first}=${it.second}" }
        } else path
        val bodyBytes = body?.toByteArray(Charsets.UTF_8)
        val length = if (bodyBytes != null && bodyBytes.isNotEmpty()) bodyBytes.size.toString() else ""
        val hash = if (bodyBytes != null && bodyBytes.isNotEmpty())
            md5Hex(bodyBytes.copyOfRange(0, minOf(bodyBytes.size, 102400))) else ""
        return listOf(method.uppercase(), ACCEPT, CONTENT_TYPE, length, ts.toString(), hash, canonicalUrl)
            .joinToString("\n")
    }

    private fun signature(method: String, url: String, body: String?, ts: Long): String {
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(secret, "HmacMD5"))
        val digest = Base64.encodeToString(mac.doFinal(canonical(method, url, body, ts).toByteArray()), Base64.NO_WRAP)
        return "$ts|2|$digest"
    }

    private fun authHeaders(method: String, url: String, body: String?, withToken: Boolean): Headers {
        val ts = System.currentTimeMillis()
        val b = Headers.Builder()
            .add("User-Agent", MODERN_UA)
            .add("Accept", ACCEPT)
            .add("x-client-token", clientToken(ts))
            .add("x-tr-signature", signature(method, url, body, ts))
            .add("x-client-info", clientInfo())
            .add("x-client-status", "0")
        if (withToken && token.isNotBlank()) b.add("Authorization", "Bearer $token")
        return b.build()
    }

    // ---------- session ----------

    private fun snippet(s: String?): String = (s ?: "").replace(Regex("\\s+"), " ").take(90)

    /** Tries the ranking-list trick first, then a guest visitor-login, on every host; reports every failure. */
    @Synchronized
    private fun bootstrap(force: Boolean = false): String {
        if (token.isNotBlank() && !force) return token
        val failures = ArrayList<String>()
        for (host in BOOTSTRAP_HOSTS) {
            val name = host.substringAfter("://").substringBefore(".")
            // A) token comes back in the x-user header of a normal signed GET
            try {
                val url = host + BOOTSTRAP_PATH
                val req = Request.Builder().url(url).headers(authHeaders("GET", url, null, false)).get().build()
                fastHttp.newCall(req).execute().use { resp ->
                    val xUser = resp.header("x-user")
                    val fresh = if (xUser != null) JSONObject(xUser).optString("token") else ""
                    if (fresh.isNotBlank()) { token = fresh; return token }
                    failures.add("$name A:${resp.code} ${snippet(resp.body?.string())}")
                }
            } catch (t: Throwable) { failures.add("$name A:${t.message?.take(60)}") }
            // B) guest login
            try {
                val url = "$host/wefeed-mobile-bff/user-api/visitor-login"
                val body = "{}"
                val req = Request.Builder().url(url).headers(authHeaders("POST", url, body, false))
                    .post(body.toRequestBody(CONTENT_TYPE.toMediaType())).build()
                fastHttp.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val xUser = resp.header("x-user")
                    var fresh = if (xUser != null) JSONObject(xUser).optString("token") else ""
                    if (fresh.isBlank()) fresh = try { JSONObject(raw).optJSONObject("data")?.optString("token").orEmpty() } catch (_: Throwable) { "" }
                    if (fresh.isNotBlank()) { token = fresh; return token }
                    failures.add("$name B:${resp.code} ${snippet(raw)}")
                }
            } catch (t: Throwable) { failures.add("$name B:${t.message?.take(60)}") }
        }
        error("MovieBox API token failed [" + failures.joinToString(" | ") + "]")
    }

    private fun api(method: String, pathOrUrl: String, body: JSONObject? = null, retry: Boolean = true): JSONObject {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else NATIVE_BASE + pathOrUrl
        if (token.isBlank()) bootstrap()
        val bodyStr = body?.toString()
        val builder = Request.Builder().url(url).headers(authHeaders(method, url, bodyStr, true))
        if (method.uppercase() == "POST") {
            builder.post((bodyStr ?: "").toRequestBody(CONTENT_TYPE.toMediaType()))
        } else builder.get()
        http.newCall(builder.build()).execute().use { resp ->
            if ((resp.code == 401 || resp.code == 441) && retry) {
                bootstrap(force = true)
                return api(method, pathOrUrl, body, retry = false)
            }
            if (!resp.isSuccessful) error("MovieBox API HTTP ${resp.code} ${snippet(resp.body?.string())}")
            return JSONObject(resp.body?.string().orEmpty())
        }
    }

    // ---------- public API ----------

    /** Returns candidate rows shaped like the other providers' search results. */
    fun search(title: String, year: String, isTv: Int): JSONArray {
        require(title.isNotBlank()) { "Title is required" }
        val payload = JSONObject().put("keyword", title.trim()).put("page", 1).put("perPage", 20)
        val data = api("POST", "/wefeed-mobile-bff/subject-api/search", payload).optJSONObject("data") ?: JSONObject()
        val items = data.optJSONArray("items") ?: data.optJSONArray("list") ?: JSONArray()
        val out = JSONArray()
        val seen = HashSet<String>()
        for (i in 0 until items.length()) {
            val raw = items.optJSONObject(i) ?: continue
            val sub = raw.optJSONObject("subject") ?: raw
            val id = sub.optString("subjectId")
            val name = sub.optString("title")
            if (id.isBlank() || name.isBlank() || !seen.add(id)) continue
            val type = sub.optInt("subjectType", 1)
            val tv = type != 1
            if (isTv >= 0 && tv != (isTv == 1)) continue
            val cover = sub.optJSONObject("cover")?.optString("url").orEmpty()
            out.put(
                JSONObject().put("id", id).put("name", name)
                    .put("year", sub.optString("releaseDate").take(4)).put("isTv", tv)
                    .put("poster", cover).put("detailPath", sub.optString("detailPath"))
                    .put("langs", JSONArray().put(JSONObject().put("id", "").put("name", "Original")))
            )
            if (out.length() >= 5) break
        }
        return out
    }

    private fun detailPathFor(subjectId: String): String = try {
        val data = api("GET", "/wefeed-mobile-bff/subject-api/get?subjectId=$subjectId").optJSONObject("data")
        val u = data?.optString("detailUrl").orEmpty()
        if (u.contains("/")) u.substringAfterLast("/") else u
    } catch (_: Throwable) { "" }

    private fun durTag(sec: Long): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = (sec % 3600) / 60; val r = sec % 60
        return " · " + if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }

    private fun qualityOf(res: String): Int =
        listOf(2160, 1440, 1080, 720, 480, 360, 240).firstOrNull { res.contains(it.toString()) } ?: 0

    /** Mirrors extract_policy_resource(): turns a signed cookie into the DASH manifest URL. */
    private fun policyMpd(cookie: String?): String? {
        if (cookie.isNullOrBlank()) return null
        Regex("Edge-Cache-Cookie=urlprefix=([^:;\\s]+)").find(cookie)?.let {
            try { return String(b64(it.groupValues[1]), Charsets.UTF_8).trimEnd('/') + "/index.mpd" } catch (_: Throwable) {}
        }
        Regex("CloudFront-Policy=([^;]+)").find(cookie)?.let {
            val raw = it.groupValues[1]
            for (variant in listOf(raw.replace('-', '+').replace('_', '='), raw)) {
                try {
                    val pad = variant + "=".repeat((4 - variant.length % 4) % 4)
                    val json = JSONObject(String(Base64.decode(pad, Base64.DEFAULT), Charsets.UTF_8))
                    val st = json.optJSONArray("Statement") ?: continue
                    for (i in 0 until st.length()) {
                        val res = st.optJSONObject(i)?.optString("Resource").orEmpty()
                        if (res.isNotBlank()) return res.trimEnd('*').trimEnd('/') + "/index.mpd"
                    }
                } catch (_: Throwable) {}
            }
        }
        return null
    }

    private fun streamRow(url: String, format: String, quality: Int, resTag: String, name: String,
                          size: String, headers: JSONObject): JSONObject =
        JSONObject().put("url", url).put("format", format)
            .put("resolutions", if (quality > 0) quality.toString() else resTag.filter { it.isDigit() })
            .put("name", name).put("headers", headers).put("langs", "Original").put("size", size)

    private fun addStreams(
        out: JSONArray, seen: MutableSet<String>, list: JSONArray?, label: String,
        domain: String?, dash: Boolean
    ) {
        if (list == null) return
        for (i in 0 until list.length()) {
            val st = list.optJSONObject(i) ?: continue
            val dur = st.optLong("duration", 0L)
            val cookie = st.optString("signCookie").ifBlank { "" }
            var url = st.optString("url")
            var isDash = dash
            if (dash || cookie.isNotBlank()) {
                policyMpd(cookie)?.let { url = it; isDash = true }
            }
            if (url.isBlank() || !seen.add(url)) continue
            val res = st.optString("resolutions")
            val q = qualityOf(res)
            val headers = JSONObject()
            if (domain != null) headers.put("User-Agent", "Mozilla/5.0").put("Referer", "$domain/").put("Origin", domain)
            else headers.put("User-Agent", MODERN_UA).put("Referer", "https://api3.aoneroom.com/")
            if (cookie.isNotBlank()) headers.put("Cookie", cookie)
            val fmt = when {
                isDash || url.substringBefore('?').lowercase().endsWith(".mpd") -> "DASH"
                url.substringBefore('?').lowercase().endsWith(".m3u8") -> "HLS"
                else -> "MP4"
            }
            val size = st.optLong("size", 0L).let { if (it > 0) it.toString() else "" }
            out.put(streamRow(url, fmt, if (q > 0) q else if (isDash) 1080 else 0, res,
                "MovieBox API $label ${if (q > 0) "${q}p" else if (isDash) "Adaptive" else res}${durTag(dur)}".trim(), size, headers))
        }
    }

    /** @return {"streams":[...],"subs":[{url,lan,lanName}]} */
    fun streams(subjectId: String, season: Int, episode: Int, detailPathHint: String): JSONObject {
        require(subjectId.isNotBlank()) { "MovieBox API subject ID is missing" }
        bootstrap()
        val detailPath = detailPathHint.ifBlank { detailPathFor(subjectId) }
        val out = JSONArray()
        val seen = HashSet<String>()
        val started = System.currentTimeMillis()

        // 1) web CDN mirrors (first domain that returns anything wins)
        for (domain in WEB_DOMAINS) {
            if (System.currentTimeMillis() - started > WEB_BUDGET_MS) break
            val url = "$domain/wefeed-h5api-bff/subject/play?subjectId=$subjectId&se=$season&ep=$episode" +
                "&detailPath=$detailPath&streamSignType=1&supportCodecs%5Bhevc%5D=1&supportCodecs%5Bh264%5D=1"
            val req = Request.Builder().url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "$domain/movies/$detailPath?id=$subjectId&type=/movie/detail&detailSe=&detailEp=&lang=en")
                .header("Accept", "application/json")
                .header("x-client-info", "{\"timezone\":\"Asia/Calcutta\"}")
                .header("x-request-lang", "en")
                .header("x-vip-restrict", "0")
                .header("x-no-high-risk-restrict", "0")
                .header("x-source", "moviebox")
                .header("Authorization", "Bearer $token")
                .get().build()
            try {
                webHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: return@use
                    val raw = data.optJSONArray("streams")
                    val dash = data.optJSONArray("dash")
                    if ((raw?.length() ?: 0) > 0 || (dash?.length() ?: 0) > 0) {
                        addStreams(out, seen, raw, "Web", domain, dash = false)
                        addStreams(out, seen, dash, "Web DASH", domain, dash = true)
                    }
                }
                if (out.length() > 0) break
            } catch (_: Throwable) { /* try next mirror */ }
        }

        // 2) native play-info
        var firstStreamId = ""
        try {
            val data = api("GET", "/wefeed-mobile-bff/subject-api/play-info?subjectId=$subjectId&se=$season&ep=$episode")
                .optJSONObject("data")
            val nativeList = data?.optJSONArray("streams")
            if (nativeList != null) {
                val filtered = JSONArray()
                for (i in 0 until nativeList.length()) {
                    val s = nativeList.optJSONObject(i) ?: continue
                    if (s.optString("url").contains("b164fbfb4347792950bdfbfb563d39d9")) continue // placeholder clip
                    if (firstStreamId.isBlank()) firstStreamId = s.optString("id")
                    filtered.put(s)
                }
                addStreams(out, seen, filtered, "Native", null, dash = false)
            }
        } catch (_: Throwable) { /* native is optional when web CDN worked */ }

        if (out.length() == 0) error("MovieBox API returned no playable streams")
        return JSONObject().put("streams", sortByQuality(out)).put("subs", subtitles(subjectId, firstStreamId, episode))
    }

    private fun sortByQuality(arr: JSONArray): JSONArray {
        val rows = (0 until arr.length()).map { arr.getJSONObject(it) }
        val sorted = rows.sortedByDescending { it.optString("resolutions").toIntOrNull() ?: 0 }
        return JSONArray().also { a -> sorted.forEach { a.put(it) } }
    }

    private fun subtitles(subjectId: String, streamId: String, episode: Int): JSONArray {
        val subs = JSONArray()
        val seen = HashSet<String>()
        fun add(o: JSONObject) {
            val u = o.optString("url")
            if (u.isBlank() || !seen.add(u)) return
            val label = o.optString("lanName").ifBlank { o.optString("language").ifBlank { "English" } }
            subs.put(JSONObject().put("url", u).put("lan", o.optString("lan", label)).put("lanName", label))
        }
        fun captionList(root: JSONObject): JSONArray {
            val d = root.opt("data")
            if (d is JSONArray) return d
            val obj = d as? JSONObject ?: return JSONArray()
            return obj.optJSONArray("extCaptions") ?: obj.optJSONArray("captions") ?: JSONArray()
        }
        if (streamId.isNotBlank()) {
            try {
                val list = captionList(api("GET",
                    "/wefeed-mobile-bff/subject-api/get-stream-captions?subjectId=$subjectId&streamId=$streamId"))
                for (i in 0 until list.length()) list.optJSONObject(i)?.let(::add)
            } catch (_: Throwable) {}
        }
        try {
            val res = streamId.ifBlank { "0" }
            val list = captionList(api("GET",
                "/wefeed-mobile-bff/subject-api/get-ext-captions?subjectId=$subjectId&resourceId=$res&episode=$episode"))
            for (i in 0 until list.length()) list.optJSONObject(i)?.let(::add)
        } catch (_: Throwable) {}
        return subs
    }
}
