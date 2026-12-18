package com.uhdstream.app

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube / Twitch / AnyFilm live channels.
 * The embedded site's own buttons are hidden (they can't be reached with a remote); our own controls
 * (Back, Play/Pause, Fit/Fill/Stretch, Speed) overlay the top of the video and are fully remote-friendly.
 * Back: 1st press hides the controls, 2nd press leaves. Touch: tap the screen to show / hide the controls.
 */
class EmbedActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var bar: LinearLayout
    private lateinit var playBtn: Button
    private lateinit var aspectBtn: Button
    private var anyfilm = false

    // 0 = Fit, 1 = Fill (zoom, crops edges), 2 = Stretch
    private var aspect = 2
    private val aspectNames = arrayOf("Fit", "Fill", "Stretch")

    private val ACCENT = Color.parseColor("#E73F93")
    private val base = "https://com.uhdstream.app/"
    private val hideBar = Runnable { bar.visibility = View.GONE }

    private val tv by lazy {
        getSharedPreferences("ui", MODE_PRIVATE).getString("mode", "") == "tv" ||
            (getSystemService(UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
    }

    private fun dp(v: Int): Int = (resources.displayMetrics.density * v).toInt()

    private fun showBar() {
        bar.visibility = View.VISIBLE
        bar.removeCallbacks(hideBar)
        bar.postDelayed(hideBar, if (tv) 8000L else 5000L)
    }

    private fun hideBarNow() {
        bar.removeCallbacks(hideBar)
        currentFocus?.clearFocus()
        bar.visibility = View.GONE
    }

    private fun togglePlay() {
        web.evaluateJavascript(if (anyfilm) ANYFILM_TOGGLE else "toggle()", null)
    }

    private fun applyAspect() {
        web.evaluateJavascript(if (anyfilm) anyfilmJs() else "setAspect($aspect)", null)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Back is handled by the back callback (1st press hides the controls, 2nd leaves)
        if (event.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (event.repeatCount == 0) togglePlay()
                    showBar()
                    return true
                }
            }
            if (bar.visibility != View.VISIBLE) {
                // First key press only brings the controls back, with focus on Play / Pause
                showBar()
                playBtn.requestFocus()
                return true
            }
            showBar()   // keep the controls up while the user moves along them
        }
        return super.dispatchKeyEvent(event)
    }

    private fun btn(label: String, action: (Button) -> Unit): Button = Button(this).apply {
        text = label
        setAllCaps(false)
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(16), dp(8), dp(16), dp(8))
        isFocusable = true
        isFocusableInTouchMode = tv   // on phones this would make every button need two taps
        fun paint(on: Boolean) {
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (on) ACCENT else 0x66000000)
            }
            setTextColor(if (on) Color.parseColor("#101624") else Color.WHITE)
        }
        paint(false)
        setOnFocusChangeListener { _, has -> paint(has) }
        setOnClickListener { showBar(); action(this) }
    }

    private fun lp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val d = JSONObject(intent.getStringExtra("data") ?: "{}")
        val url = d.getJSONArray("sources").getJSONObject(0).getString("url")
        val twitch = url.contains("twitch.tv")
        anyfilm = url.contains("anyfilmtv.pages.dev")

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient()
            // The page never takes remote focus; our own buttons do (otherwise D-pad Down "falls into" the page and the buttons stop responding)
            isFocusable = false
            isFocusableInTouchMode = false
            if (anyfilm) webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    view.evaluateJavascript(anyfilmJs(), null)   // hide the site's own buttons, go full screen
                }
            }
        }

        bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xEE000000.toInt(), 0x00000000))
            setPadding(dp(24), dp(8), dp(24), dp(22))
        }
        bar.addView(btn("←") { finish() }, LinearLayout.LayoutParams(-2, -2))
        bar.addView(TextView(this).apply {
            text = d.optString("title"); setTextColor(Color.WHITE); textSize = 15f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(14), 0, dp(14), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        playBtn = btn("Play / Pause") { togglePlay() }
        bar.addView(playBtn, lp())
        aspectBtn = btn(aspectNames[aspect]) { b ->
            aspect = (aspect + 1) % aspectNames.size
            b.text = aspectNames[aspect]
            applyAspect()
        }
        bar.addView(aspectBtn, lp())
        if (!twitch && !anyfilm) bar.addView(btn("Speed") { speedDialog() }, lp())

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        setContentView(root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())

        // Tap the screen to show / hide the controls
        web.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP) { if (bar.visibility == View.VISIBLE) hideBarNow() else showBar() }
            false
        }
        // Back: 1st press hides the controls, 2nd press leaves the player
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (bar.visibility == View.VISIBLE) hideBarNow() else finish() }
        })
        showBar()
        if (tv) playBtn.requestFocus()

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
                    playerVars:{autoplay:1,controls:0,fs:0,disablekb:1,modestbranding:1,rel:0,iv_load_policy:3,playsinline:1,origin:"https://com.uhdstream.app"}})}
                    function toggle(){p.getPlayerState()==1?p.pauseVideo():p.playVideo()}</script>""")
            }
        }.start()
    }

    // YouTube / Twitch iframe: 16:9 box centred on screen, then Fit (as is), Fill (uniform zoom to cover) or Stretch (to the whole screen, +9%)
    private fun show(script: String) = web.loadDataWithBaseURL(base,
        "<style>html,body{margin:0;width:100%;height:100%;background:#000000;overflow:hidden}#p{width:100%;height:100%}" +
        "iframe{position:fixed;left:50%;top:50%;width:100vw!important;height:56.25vw!important;border:0}</style><div id=\"p\"></div>" +
        "<script>var AM=$aspect;function setAspect(m){AM=m;fit()}" +
        "function fit(){var f=document.querySelector('iframe');if(!f)return;var vr=innerHeight/(innerWidth*0.5625),t;" +
        "if(AM==0)t='scale(1,1)';else if(AM==1){var s=Math.max(1,vr);t='scale('+s+','+s+')'}else t='scale(1.09,'+(vr*1.09)+')';" +
        "f.style.transform='translate(-50%,-50%) '+t}setInterval(fit,500)</script>$script",
        "text/html", "UTF-8", null)

    // AnyFilm page: hide the site's own player buttons, make its <video> fill the screen, apply Fit / Fill / Stretch
    private fun anyfilmJs(): String = """
        (function(){
          window.__uhdAM=$aspect;
          var M=['contain','cover','fill'];
          function fix(doc){try{
            var s=doc.getElementById('__uhd');
            if(!s){s=doc.createElement('style');s.id='__uhd';(doc.head||doc.documentElement).appendChild(s)}
            s.textContent='video::-webkit-media-controls{display:none!important}'+
              'video{position:fixed!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;'+
              'max-width:none!important;max-height:none!important;z-index:2147483646!important;background:#000!important;'+
              'object-fit:'+M[window.__uhdAM]+'!important}html,body{overflow:hidden!important;background:#000!important}';
            doc.querySelectorAll('video').forEach(function(v){v.removeAttribute('controls');v.controls=false});
            doc.querySelectorAll('iframe').forEach(function(f){try{if(f.contentDocument)fix(f.contentDocument)}catch(e){}});
          }catch(e){}}
          fix(document);
          if(window.__uhdI)clearInterval(window.__uhdI);
          window.__uhdI=setInterval(function(){fix(document)},700);
        })();
    """.trimIndent()

    private val ANYFILM_TOGGLE = "(function(){function f(d){var v=d.querySelector('video');if(v)return v;" +
        "var fr=d.querySelectorAll('iframe');for(var i=0;i<fr.length;i++){try{var r=f(fr[i].contentDocument);if(r)return r}catch(e){}}return null}" +
        "var v=f(document);if(v){v.paused?v.play():v.pause()}})()"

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
