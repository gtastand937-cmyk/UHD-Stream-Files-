package com.uhdstream.app

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** YouTube / Twitch live channels in their official embedded players. Buttons sit above the video, not on it. */
class EmbedActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var bar: LinearLayout
    private val hideBar = Runnable { bar.visibility = android.view.View.GONE }

    private fun showBar() {
        bar.visibility = android.view.View.VISIBLE
        bar.removeCallbacks(hideBar)
        bar.postDelayed(hideBar, 5000)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode != android.view.KeyEvent.KEYCODE_BACK) {
            val hidden = bar.visibility != android.view.View.VISIBLE
            showBar()
            if (hidden) { bar.getChildAt(0).requestFocus(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    private val base = "https://com.uhdstream.app/"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val d = JSONObject(intent.getStringExtra("data") ?: "{}")
        val url = d.getJSONArray("sources").getJSONObject(0).getString("url")
        val twitch = url.contains("twitch.tv")
        val anyfilm = url.contains("anyfilmtv.pages.dev")

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient()
            if (anyfilm) webViewClient = android.webkit.WebViewClient()
        }
        fun btn(label: String, action: () -> Unit) = Button(this).apply { text = label; setOnClickListener { action() } }
        bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(btn("←") { finish() })
        bar.addView(TextView(this).apply { text = d.optString("title"); setTextColor(Color.WHITE); maxLines = 1 },
            LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(btn("Play / Pause") {
            web.evaluateJavascript(
                if (anyfilm) "(function(){var v=document.querySelector('video');if(v){v.paused?v.play():v.pause()}})()" else "toggle()", null)
        })
        if (!twitch && !anyfilm) bar.addView(btn("Speed") { speedDialog() })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(bar)
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        })

        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        web.setOnTouchListener { _, _ -> showBar(); false }
        showBar()

        if (anyfilm) {
            web.loadUrl(url)
        } else if (twitch) {
            val name = Regex("twitch\\.tv/([A-Za-z0-9_]+)").find(url)?.groupValues?.get(1) ?: return fail()
            show("""<script src="https://player.twitch.tv/js/embed/v1.js"></script><script>
                var p=new Twitch.Player("p",{channel:"$name",width:"100%",height:"100%",controls:false,parent:["com.uhdstream.app"]});
                function toggle(){p.isPaused()?p.play():p.pause()}</script>""")
        } else Thread {
            val id = videoId(url)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (id == null) fail() else show("""<script src="https://www.youtube.com/iframe_api"></script><script>
                    var p;function onYouTubeIframeAPIReady(){p=new YT.Player("p",{videoId:"$id",width:"100%",height:"100%",
                    playerVars:{autoplay:1,controls:0,playsinline:1,origin:"https://com.uhdstream.app"}})}
                    function toggle(){p.getPlayerState()==1?p.pauseVideo():p.playVideo()}</script>""")
            }
        }.start()
    }

    private fun show(script: String) = web.loadDataWithBaseURL(base,
        "<style>html,body,#p{margin:0;width:100%;height:100%;background:#000000}</style><div id=\"p\"></div>$script" +
        // Stretch the 16:9 video to the whole screen, then enlarge to 109%
        "<style>iframe{position:fixed;left:50%;top:50%;width:100vw!important;height:56.25vw!important;border:0}</style>" +
        "<script>setInterval(function(){var f=document.querySelector('iframe');if(f)f.style.transform=" +
        "'translate(-50%,-50%) scale(1.09,'+(innerHeight/(innerWidth*0.5625)*1.09)+')'},500)</script>",
        "text/html", "UTF-8", null)

    private fun fail() {
        Toast.makeText(this, "This channel isn't live right now", Toast.LENGTH_LONG).show()
        finish()
    }

    // Channel "/live" links don't carry a video ID, so read it from the page's canonical link
    private fun videoId(url: String): String? {
        Regex("(?:v=|youtu\\.be/|/embed/|/live/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])").find(url)?.let { return it.groupValues[1] }
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            c.setRequestProperty("Cookie", "SOCS=CAI")
            val html = c.inputStream.bufferedReader().use { it.readText() }
            Regex("rel=\"canonical\" href=\"https://www\\.youtube\\.com/watch\\?v=([A-Za-z0-9_-]{11})\"").find(html)?.groupValues?.get(1)
        } catch (_: Exception) {
            null
        }
    }

    private fun speedDialog() {
        val speeds = arrayOf("0.5", "0.75", "1", "1.25", "1.5", "2")
        AlertDialog.Builder(this).setTitle("Speed").setItems(speeds.map { "${it}x" }.toTypedArray()) { _, i ->
            web.evaluateJavascript("p.setPlaybackRate(${speeds[i]})", null)
        }.show()
    }

    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }
}
