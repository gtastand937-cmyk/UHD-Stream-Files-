package com.moviebox.app.providers

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import com.moviebox.app.providers.castle.CastleNetworkClient
import com.moviebox.app.providers.movieboxanyfilm.MovieBoxDirectSearchClient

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
    const val MOVIEBOX_INTERNAL = "moviebox_internal"
    const val MOVIEBOX_API = "moviebox_api"
    const val CASTLE_TV = "castle_tv"


    @Volatile private var ready = false
    @Volatile private var appCtx: Context? = null

    @Synchronized
    fun init(context: Context) {
        if (ready) return
        appCtx = context.applicationContext
        // drop stored data of providers that no longer exist
        for (name in listOf("mxplayer_ep_cache", "uhd_prov_moviebox")) {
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
            MOVIEBOX_INTERNAL -> {
                val found = try { MovieBoxProClient.search(title, year, isTv) } catch (_: Throwable) { JSONArray() }
                for (i in 0 until found.length()) {
                    val item = found.getJSONObject(i)
                    if (filterSubject(item.optString("name"), item.optString("year"), item.optBoolean("isTv"),
                            title, year, isTv)) out.put(item)
                }
                // AnyFilm's direct signed search is used as a fallback if the current internal
                // provider returns no match. Playback remains on UHD Stream's existing resolver.
                if (out.length() == 0) {
                    val context = appCtx
                    if (context != null) {
                        val fallback = MovieBoxDirectSearchClient.searchFirstMatch(
                            context, title, when (isTv) { 1 -> true; 0 -> false; else -> null })
                        if (fallback != null && filterSubject(fallback.name, fallback.year, fallback.isTvShow,
                                title, year, isTv)) {
                            out.put(JSONObject()
                                .put("id", fallback.id)
                                .put("name", fallback.name)
                                .put("year", fallback.year ?: "")
                                .put("isTv", fallback.isTvShow)
                                .put("poster", fallback.poster)
                                .put("langs", JSONArray().put(lang("", "Original"))))
                        }
                    }
                }
            }
            MOVIEBOX_API -> {
                val found = MovieBoxApiClient.search(title, year, isTv)
                for (i in 0 until found.length()) {
                    val item = found.getJSONObject(i)
                    if (filterSubject(item.optString("name"), item.optString("year"), item.optBoolean("isTv"),
                            title, year, isTv)) out.put(item)
                }
            }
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
            MOVIEBOX_INTERNAL -> {
                val result = MovieBoxProClient.streams(subjectId, season, episode)
                val returnedStreams = result.optJSONArray("streams") ?: JSONArray()
                val returnedSubs = result.optJSONArray("subs") ?: JSONArray()
                for (i in 0 until returnedStreams.length()) streams.put(returnedStreams.getJSONObject(i))
                for (i in 0 until returnedSubs.length()) {
                    val c = returnedSubs.getJSONObject(i)
                    subs.put(subJson(c.optString("url"), c.optString("lan"), c.optString("lanName")))
                }
            }
            MOVIEBOX_API -> {
                val result = MovieBoxApiClient.streams(subjectId, season.coerceAtLeast(0), episode.coerceAtLeast(0), resourceId)
                val returnedStreams = result.optJSONArray("streams") ?: JSONArray()
                val returnedSubs = result.optJSONArray("subs") ?: JSONArray()
                for (i in 0 until returnedStreams.length()) streams.put(returnedStreams.getJSONObject(i))
                for (i in 0 until returnedSubs.length()) {
                    val c = returnedSubs.getJSONObject(i)
                    subs.put(subJson(c.optString("url"), c.optString("lan"), c.optString("lanName")))
                }
            }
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
