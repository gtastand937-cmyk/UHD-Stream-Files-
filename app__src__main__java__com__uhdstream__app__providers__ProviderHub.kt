package com.uhdstream.app.providers

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import com.uhdstream.app.providers.castle.CastleNetworkClient

/**
 * Single entry point the WebView bridge talks to. Every provider call is isolated: any exception
 * (including Errors from bad parsing) is caught here and turned into {"ok":false,"error":...}, so a
 * broken provider can never crash the app or affect another provider.
 *
 * Output follows UHD Stream's existing stream record (url / format / resolutions / name / headers /
 * langs / size) so the existing player, quality dialog and download sheet work unchanged.
 */
object ProviderHub {
    private const val TAG = "ProviderHub"
    const val CASTLE_TV = "castle_tv"
    const val MOVIEBOX_WEB = "moviebox_web"


    @Volatile private var ready = false

    @Synchronized
    fun init(context: Context) {
        if (ready) return
        // drop stored data of providers that no longer exist
        for (name in listOf("mxplayer_ep_cache")) {
            try { context.applicationContext.deleteSharedPreferences(name) } catch (_: Throwable) {}
        }
        ready = true
    }

    private fun norm(s: String?): String {
        val plain = java.text.Normalizer.normalize(s ?: "", java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]|\\{[^\\}]*\\}"), " ")
        return plain.replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\s+"), " ")
    }

    private fun titleMatches(want: String, got: String): Boolean {
        val w = norm(want)
        if (w.isBlank()) return false
        val wCompact = w.replace(" ", "")
        val wTokens = w.split(" ").filter { it.length > 1 }.toSet()
        val g = norm(got)
        if (g.isBlank()) return false
        val gCompact = g.replace(" ", "")
        if (gCompact == wCompact) return true
        if (wCompact.length >= 5 && gCompact.length >= 5 &&
            (gCompact.contains(wCompact) || wCompact.contains(gCompact)) &&
            kotlin.math.abs(gCompact.length - wCompact.length) <= maxOf(8, wCompact.length / 3)
        ) return true
        val gTokens = g.split(" ").filter { it.length > 1 }.toSet()
        val overlap = wTokens.intersect(gTokens).size
        val union = wTokens.union(gTokens).size
        return union > 0 && overlap >= 2 && overlap.toDouble() / union >= 0.72
    }

    private fun yearOk(want: String, got: String?): Boolean {
        val a = want.take(4).toIntOrNull() ?: return true
        val b = got?.take(4)?.toIntOrNull() ?: return true
        return kotlin.math.abs(a - b) <= 1
    }

    private fun lang(id: String, name: String) = JSONObject().put("id", id).put("name", name)

    private fun cand(id: String, name: String, year: String?, isTv: Boolean, poster: String, langs: List<JSONObject>) =
        JSONObject().put("id", id).put("name", name).put("year", year ?: "").put("isTv", isTv).put("poster", poster)
            .put("langs", JSONArray(langs.ifEmpty { listOf(lang("", "Original")) }))

    /** @param isTv 1 = series, 0 = movie, -1 = unknown */
    fun search(provider: String, title: String, year: String, isTv: Int): String = guarded {
        val out = JSONArray()
        when (provider) {
            CASTLE_TV -> {
                val found = runBlocking { CastleNetworkClient.search(title, 1) }
                for (item in found) {
                    if (!filterSubject(item.name, item.year, item.isTvShow, title, year, isTv)) continue
                    val langs = JSONArray()
                    item.resourceDetectors.forEach { langs.put(lang(it.resourceId, it.name)) }
                    val firstLang = item.resourceDetectors.firstOrNull()?.resourceId ?: ""
                    out.put(JSONObject()
                        .put("id", item.id)
                        .put("name", item.name)
                        .put("year", item.year ?: "")
                        .put("isTv", item.isTvShow)
                        .put("poster", item.poster)
                        .put("detailPath", firstLang)
                        .put("langs", langs))
                }
            }
            MOVIEBOX_WEB -> {
                for (item in MovieBoxNetworkClient.search(title, year, isTv)) {
                    if (!filterSubject(item.title, item.year, item.isTv, title, year, isTv)) continue
                    // One candidate per MovieBox audio/dub ID. The actual detail path is
                    // retained separately for MovieBox's play and caption endpoints.
                    val langs = JSONArray().put(lang("", item.language))
                    out.put(JSONObject()
                        .put("id", item.id)
                        .put("name", item.title)
                        .put("year", item.year)
                        .put("isTv", item.isTv)
                        .put("poster", item.poster)
                        .put("detailPath", item.detailPath)
                        .put("fallbackSubjectId", item.fallbackId)
                        .put("fallbackDetailPath", item.fallbackPath)
                        .put("langs", langs))
                }
            }
            else -> throw IllegalArgumentException("unknown provider $provider")
        }
        val result = JSONObject().put("ok", true).put("items", out)
        result.toString()
    }

    private fun filterSubject(name: String, got: String?, gotTv: Boolean, want: String, wantYear: String, isTv: Int) =
        titleMatches(want, name) && yearOk(wantYear, got) && (isTv < 0 || (isTv == 1) == gotTv)

    fun streams(provider: String, subjectId: String, isTv: Int, season: Int, episode: Int, resourceId: String): String = guarded {
        val streams = JSONArray()
        val subs = JSONArray()
        val se = season.coerceAtLeast(1)
        val ep = episode.coerceAtLeast(1)
        when (provider) {
            CASTLE_TV -> {
                val result = runBlocking {
                    CastleNetworkClient.getPlayInfo(subjectId, episode.coerceAtLeast(1), season.coerceAtLeast(1),
                        resourceId.takeIf { it.isNotBlank() })
                }
                val headers = JSONObject().put("User-Agent", "okhttp/4.9.0")
                for (item in result.streamList) {
                    if (item.cookie.isNotBlank()) headers.put("Cookie", item.cookie)
                    streams.put(streamJson(item.url, "", item.quality, "Castle TV ${item.quality}",
                        headers, "", item.size))
                }
                for (item in result.subTitleList) {
                    subs.put(subJson(item.url, item.language, item.language))
                }
            }
            MOVIEBOX_WEB -> {
                val result = MovieBoxNetworkClient.streams(subjectId, isTv, season, episode, resourceId)
                for (i in 0 until result.streams.length()) streams.put(result.streams.opt(i))
                for (i in 0 until result.subtitles.length()) subs.put(result.subtitles.opt(i))
            }
            else -> throw IllegalArgumentException("unknown provider $provider")
        }
        if (streams.length() == 0) throw IllegalStateException("no playable streams returned")
        JSONObject().put("ok", true).put("streams", streams).put("subs", subs).toString()
    }

    private fun digits(q: String): Int = q.filter { it.isDigit() }.toIntOrNull() ?: 0

    private fun streamJson(url: String, hint: String, quality: String, name: String, headers: JSONObject, langs: String, size: String): JSONObject {
        val path = url.substringBefore("?").lowercase()
        val fmt = when {
            path.endsWith(".m3u8") -> "HLS"
            path.endsWith(".mpd") -> "DASH"
            path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm") -> "MP4"
            hint.isNotEmpty() -> hint
            else -> hint.uppercase().ifBlank { "AUTO" }
        }
        val h = digits(quality)
        return JSONObject().put("url", url).put("format", fmt).put("resolutions", if (h > 0) h.toString() else "")
            .put("name", name).put("headers", headers).put("langs", langs).put("size", size)
    }

    private fun subJson(url: String, lang: String, label: String) =
        JSONObject().put("url", url).put("lan", lang).put("lanName", label)

    private inline fun guarded(block: () -> String): String = try {
        block()
    } catch (t: Throwable) {
        Log.w(TAG, "provider call failed", t)
        JSONObject().put("ok", false).put("error", (t.message ?: t.javaClass.simpleName).take(700)).toString()
    }
}
