package com.htmlwallpaper

import android.app.Presentation
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Hình nền động chạy một file HTML bằng WebView.
 *
 * Vì sao dùng VirtualDisplay + Presentation mà không vẽ WebView lên Canvas của hình nền:
 * cách vẽ Canvas là "software draw" nên không chạy được WebGL (Spine WebGL, three.js...).
 * Đặt WebView trong Presentation trên một VirtualDisplay (Surface = Surface của hình nền)
 * thì WebView vẫn render bằng GPU, WebGL chạy bình thường.
 */
class HtmlWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = HtmlEngine()

    private inner class HtmlEngine : Engine(), SensorEventListener {

        private val ctx = this@HtmlWallpaperService
        private val prefs = Prefs.of(ctx)
        private val main = Handler(Looper.getMainLooper())

        private var holder: SurfaceHolder? = null
        private var vDisplay: VirtualDisplay? = null
        private var presentation: Presentation? = null
        private var web: WebView? = null

        private var fixedScale = 100        // % độ phân giải đang áp lên Surface
        private var lastDownAt = 0L         // chống bắn trùng cú chạm (touch + COMMAND_TAP)
        private var lastSensorAt = 0L
        private var sensorOn = false
        private var lowBattery = false
        private var needRestart = false     // màn hình vừa tắt, lần hiện tiếp theo sẽ chạy lại cảnh
        private val rot = FloatArray(9)

        private val sensorManager = ctx.getSystemService(SensorManager::class.java)

        private val assetLoader = WebViewAssetLoader.Builder()
            .setDomain(DOMAIN)
            .addPathHandler("/lib/", WebViewAssetLoader.InternalStoragePathHandler(ctx, Library.root(ctx)))
            .build()

        // Giữ tham chiếu mạnh, SharedPreferences chỉ giữ weak reference.
        private val prefListener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, key -> main.post { onPrefChanged(key) } }

        private val batteryReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) = updateBattery(i)
        }

        private val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                needRestart = true
            }
        }

        // ---------------------------------------------------------------- vòng đời

        override fun onCreate(surfaceHolder: SurfaceHolder?) {
            super.onCreate(surfaceHolder)
            holder = surfaceHolder
            // Mặc định bề mặt hình nền chỉ có 16-bit màu (RGB_565) => màu bạc, bị sọc; đổi sang 32-bit.
            surfaceHolder?.setFormat(PixelFormat.RGBA_8888)
            setTouchEventsEnabled(true)
            prefs.registerOnSharedPreferenceChangeListener(prefListener)
            updateBattery(
                ContextCompat.registerReceiver(
                    ctx, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            )
            ContextCompat.registerReceiver(
                ctx, screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        override fun onSurfaceCreated(surfaceHolder: SurfaceHolder?) {
            super.onSurfaceCreated(surfaceHolder)
            if (surfaceHolder != null) applyFixedSize(surfaceHolder)
        }

        override fun onSurfaceChanged(surfaceHolder: SurfaceHolder?, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(surfaceHolder, format, width, height)
            if (surfaceHolder != null && width > 0 && height > 0) rebuild(surfaceHolder, width, height)
        }

        override fun onSurfaceDestroyed(surfaceHolder: SurfaceHolder?) {
            teardown()
            super.onSurfaceDestroyed(surfaceHolder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            applyVisibility(visible)
        }

        override fun onDestroy() {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            try { ctx.unregisterReceiver(batteryReceiver) } catch (e: Throwable) { Log.w(TAG, e) }
            try { ctx.unregisterReceiver(screenReceiver) } catch (e: Throwable) { Log.w(TAG, e) }
            main.removeCallbacksAndMessages(null)
            teardown()
            super.onDestroy()
        }

        // ---------------------------------------------------------------- dựng WebView

        /** Độ phân giải < 100%: thu nhỏ buffer của Surface, hệ thống tự phóng to lên màn hình. */
        private fun applyFixedSize(h: SurfaceHolder) {
            val s = prefs.getInt(Prefs.KEY_SCALE, 100).coerceIn(30, 100)
            if (s < 100) {
                val dm = ctx.resources.displayMetrics
                h.setFixedSize(
                    (dm.widthPixels * s / 100).coerceAtLeast(2),
                    (dm.heightPixels * s / 100).coerceAtLeast(2)
                )
            } else if (fixedScale < 100) {
                h.setSizeFromLayout()
            }
            fixedScale = s
        }

        private fun rebuild(h: SurfaceHolder, width: Int, height: Int) {
            teardown()
            try {
                val dm = ctx.resources.displayMetrics
                val density = (dm.densityDpi * fixedScale / 100f).roundToInt().coerceAtLeast(80)

                val vd = ctx.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                    "HtmlWallpaper", width, height, density, h.surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                )
                vDisplay = vd

                val p = Presentation(ctx, vd.display)
                // WebView cần cửa sổ tăng tốc phần cứng
                p.window?.setFlags(
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                )
                val wv = WebView(p.context)
                configure(wv)
                p.setContentView(wv, ViewGroup.LayoutParams(width, height))
                p.show() // bắt buộc gọi show(), thiếu là màn hình trắng
                presentation = p
                web = wv

                loadPage(wv)
                needRestart = false
                applyVisibility(isVisible)
            } catch (t: Throwable) {
                Log.e(TAG, "Không dựng được WebView trên VirtualDisplay", t)
                teardown()
            }
        }

        private fun teardown() {
            stopSensor()
            try { presentation?.dismiss() } catch (e: Throwable) { Log.w(TAG, e) }
            presentation = null
            web?.let { w ->
                try {
                    w.stopLoading()
                    (w.parent as? ViewGroup)?.removeView(w)
                    w.destroy()
                } catch (e: Throwable) { Log.w(TAG, e) }
            }
            web = null
            try { vDisplay?.release() } catch (e: Throwable) { Log.w(TAG, e) }
            vDisplay = null
        }

        @Suppress("SetJavaScriptEnabled")
        private fun configure(wv: WebView) {
            wv.setBackgroundColor(Color.BLACK)
            wv.isVerticalScrollBarEnabled = false
            wv.isHorizontalScrollBarEnabled = false
            wv.overScrollMode = View.OVER_SCROLL_NEVER
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false // cho phép <audio autoplay>
                allowFileAccess = false
                allowContentAccess = false
                setSupportZoom(false)
            }

            // Script chỉnh âm lượng/tắt tiếng/tạm dừng: chèn trước khi trang chạy nếu WebView hỗ trợ.
            val docStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            if (docStart) {
                WebViewCompat.addDocumentStartJavaScript(wv, patchScript(), setOf("https://$DOMAIN"))
            }

            wv.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                    if (m != null) Log.d(TAG, "JS: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                    return true
                }
            }
            wv.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?, request: WebResourceRequest?
                ): WebResourceResponse? = request?.url?.let { assetLoader.shouldInterceptRequest(it) }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (!docStart) view?.evaluateJavascript(patchScript(), null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!docStart) view?.evaluateJavascript(patchScript(), null)
                    pushAudioState()
                    pushFps()
                    if (!isVisible) js("window.__wpPause&&window.__wpPause()")
                }
            }
        }

        private fun loadPage(wv: WebView) {
            val id = prefs.getString(Prefs.KEY_ACTIVE, null)
            if (id != null && Library.htmlFile(ctx, id).exists()) {
                val v = prefs.getLong(Prefs.KEY_VERSION, 0L)
                wv.loadUrl("https://$DOMAIN/lib/$id/index.html?v=$v")
            } else {
                wv.loadDataWithBaseURL(null, EMPTY_HTML, "text/html", "utf-8", null)
            }
        }

        private fun js(code: String) {
            web?.evaluateJavascript(code, null)
        }

        // ---------------------------------------------------------------- cài đặt

        private fun onPrefChanged(key: String?) {
            when (key) {
                Prefs.KEY_VERSION -> web?.let { loadPage(it) }
                Prefs.KEY_MUTED, Prefs.KEY_VOLUME -> pushAudioState()
                Prefs.KEY_FPS, Prefs.KEY_LOW_BATTERY -> pushFps()
                Prefs.KEY_GYRO -> if (isVisible) {
                    if (prefs.getBoolean(Prefs.KEY_GYRO, true)) startSensor() else stopSensor()
                }
                Prefs.KEY_SCALE -> holder?.let { applyFixedSize(it) } // đổi kích thước => onSurfaceChanged => dựng lại
            }
        }

        private fun audioGain(): Float = prefs.getInt(Prefs.KEY_VOLUME, 100).coerceIn(0, 300) / 100f

        private fun isMuted(): Boolean = prefs.getBoolean(Prefs.KEY_MUTED, false)

        /** FPS thực tế: theo cài đặt, và tối đa 30 khi pin yếu (nếu bật tuỳ chọn). 0 = không giới hạn. */
        private fun effectiveFps(): Int {
            var fps = prefs.getInt(Prefs.KEY_FPS, 60)
            if (lowBattery && prefs.getBoolean(Prefs.KEY_LOW_BATTERY, true) && (fps == 0 || fps > 30)) fps = 30
            return fps
        }

        /** Script chèn vào trang: bọc audio + bộ giới hạn FPS, kèm trạng thái hiện tại. */
        private fun patchScript(): String = PATCH_JS + String.format(
            Locale.US,
            "\nwindow.__wpGain=%.2f;window.__wpMuted=%b;window.__wpFps=%d;",
            audioGain(), isMuted(), effectiveFps()
        )

        private fun pushAudioState() {
            js(
                String.format(
                    Locale.US,
                    "window.__wpGain=%.2f;window.__wpMuted=%b;window.__wpFix&&window.__wpFix()",
                    audioGain(), isMuted()
                )
            )
        }

        private fun pushFps() {
            js("window.__wpFps=" + effectiveFps())
        }

        private fun updateBattery(i: Intent?) {
            if (i == null) return
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val low = level >= 0 && scale > 0 && level * 100 / scale <= LOW_BATTERY_PERCENT && !plugged
            if (low != lowBattery) {
                lowBattery = low
                pushFps()
            }
        }

        /**
         * Bật lại màn hình: chạy lại cảnh (và nhạc) từ đầu.
         * Với trang nhiều cảnh (có hàm show(i); biến cảnh hiện tại là `scene` ở bản mẫu mới hoặc `n` ở bản cũ)
         * thì gọi show(cảnh hiện tại) hoặc show(0).
         * Mọi trang đều nhận sự kiện 'wallpaperwake'; trang tự xử lý thì gọi preventDefault().
         */
        private fun restartScene() {
            val mode = prefs.getInt(Prefs.KEY_WAKE, 1)
            if (mode == 0) return
            val target = if (mode == 2) "0" else "cur"
            val audio = if (prefs.getBoolean(Prefs.KEY_WAKE_AUDIO, true))
                "document.querySelectorAll('audio,video').forEach(function(m){try{m.currentTime=0}catch(e){}});"
            else ""
            js(
                "(function(){try{" + audio +
                    "var ev=new CustomEvent('wallpaperwake',{detail:{mode:" + mode + "},cancelable:true});" +
                    "if(!window.dispatchEvent(ev))return;" +
                    "if(typeof show!=='function')return;" +
                    "var cur=typeof scene!=='undefined'?scene:(typeof n!=='undefined'?n:0);" +
                    "show(" + target + ")" +
                    "}catch(e){}})()"
            )
        }

        /** Ẩn (khoá máy, mở app khác...) thì dừng render, dừng nhạc, tắt cảm biến để đỡ tốn pin. */
        private fun applyVisibility(visible: Boolean) {
            val w = web ?: return
            if (visible) {
                w.onResume()
                js("window.__wpResume&&window.__wpResume()")
                startSensor()
                if (needRestart) {
                    needRestart = false
                    restartScene()
                }
            } else {
                js("window.__wpPause&&window.__wpPause()")
                w.onPause()
                stopSensor()
            }
        }

        // ---------------------------------------------------------------- chạm

        override fun onTouchEvent(event: MotionEvent?) {
            super.onTouchEvent(event)
            val w = web ?: return
            if (event == null) return
            if (event.actionMasked == MotionEvent.ACTION_DOWN) lastDownAt = SystemClock.uptimeMillis()
            val copy = MotionEvent.obtain(event)
            if (fixedScale < 100) {
                val k = fixedScale / 100f
                copy.transform(Matrix().apply { setScale(k, k) })
            }
            copy.source = InputDevice.SOURCE_TOUCHSCREEN
            w.dispatchTouchEvent(copy)
            copy.recycle()
        }

        /** Nhiều launcher không chuyển cú chạm cho hình nền mà chỉ gửi lệnh "tap". */
        override fun onCommand(
            action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean
        ): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP &&
                SystemClock.uptimeMillis() - lastDownAt > 700
            ) {
                injectTap(x, y)
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        private fun injectTap(x: Int, y: Int) {
            val w = web ?: return
            val k = fixedScale / 100f
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x * k, y * k, 0)
            val up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x * k, y * k, 0)
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            w.dispatchTouchEvent(down)
            down.recycle()
            main.postDelayed({
                web?.dispatchTouchEvent(up)
                up.recycle()
            }, 40)
        }

        // ---------------------------------------------------------------- gyro -> deviceorientation

        private fun startSensor() {
            if (sensorOn || web == null || !prefs.getBoolean(Prefs.KEY_GYRO, true)) return
            val s = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
                ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
                ?: return
            sensorOn = sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        }

        private fun stopSensor() {
            if (!sensorOn) return
            sensorManager.unregisterListener(this)
            sensorOn = false
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null) return
            val now = SystemClock.uptimeMillis()
            if (now - lastSensorAt < 33) return // ~30 lần/giây là đủ
            lastSensorAt = now

            val v = if (event.values.size > 4) event.values.copyOf(4) else event.values
            SensorManager.getRotationMatrixFromVector(rot, v)
            val (alpha, beta, gamma) = toDeviceOrientation(rot)
            js(
                String.format(
                    Locale.US,
                    "window.dispatchEvent(new DeviceOrientationEvent('deviceorientation'," +
                        "{alpha:%.2f,beta:%.2f,gamma:%.2f,absolute:false}))",
                    alpha, beta, gamma
                )
            )
        }

        /** Đổi ma trận xoay Android sang alpha/beta/gamma theo đặc tả W3C DeviceOrientation (độ). */
        private fun toDeviceOrientation(r: FloatArray): Triple<Double, Double, Double> {
            val m = DoubleArray(9) { r[it].toDouble() }
            var alpha: Double
            var beta: Double
            val gamma: Double
            if (m[8] > 0) {
                alpha = atan2(-m[1], m[4])
                beta = asin(m[7])
                gamma = atan2(-m[6], m[8])
            } else if (m[8] < 0) {
                alpha = atan2(m[1], -m[4])
                beta = -asin(m[7])
                beta += if (beta >= 0) -PI else PI
                gamma = atan2(m[6], -m[8])
            } else if (m[6] > 0) {
                alpha = atan2(-m[1], m[4])
                beta = asin(m[7])
                gamma = -PI / 2
            } else if (m[6] < 0) {
                alpha = atan2(m[1], -m[4])
                beta = -asin(m[7])
                beta += if (beta >= 0) -PI else PI
                gamma = -PI / 2
            } else {
                alpha = atan2(m[3], m[0])
                beta = if (m[7] > 0) PI / 2 else -PI / 2
                gamma = 0.0
            }
            if (alpha < 0) alpha += 2 * PI
            return Triple(Math.toDegrees(alpha), Math.toDegrees(beta), Math.toDegrees(gamma))
        }
    }

    companion object {
        private const val TAG = "HtmlWallpaper"
        private const val DOMAIN = "appassets.androidplatform.net"
        private const val LOW_BATTERY_PERCENT = 20

        private const val EMPTY_HTML =
            "<body style='margin:0;height:100vh;display:flex;align-items:center;justify-content:center;" +
                "background:#111;color:#bbb;font:16px sans-serif;text-align:center'>" +
                "Chưa chọn file HTML.<br>Mở app HTML Wallpaper để chọn.</body>"

        /**
         * Chèn vào trang trước khi nó chạy:
         * - bọc volume/muted của <audio>/<video> để app chỉnh được âm lượng (nhân hệ số) và tắt tiếng
         *   mà không làm hỏng logic âm thanh của chính trang; thêm tạm dừng/tiếp tục khi hình nền bị ẩn;
         * - bọc requestAnimationFrame để giới hạn FPS (window.__wpFps, 0 = không giới hạn).
         */
        private val PATCH_JS = """
            (function(){
              if(window.__wpAudio)return;window.__wpAudio=1;
              window.__wpGain=1;window.__wpMuted=false;window.__wpFps=0;
              var P=HTMLMediaElement.prototype,
                  vd=Object.getOwnPropertyDescriptor(P,'volume'),
                  md=Object.getOwnPropertyDescriptor(P,'muted');
              function clamp(x){return Math.max(0,Math.min(1,x))}
              function bv(m){if(m.__wpV===undefined)m.__wpV=vd.get.call(m);return m.__wpV}
              function bm(m){if(m.__wpM===undefined)m.__wpM=md.get.call(m);return m.__wpM}
              function fix(m){vd.set.call(m,clamp(bv(m)*window.__wpGain));md.set.call(m,window.__wpMuted||bm(m))}
              Object.defineProperty(P,'volume',{configurable:true,
                get:function(){return bv(this)},
                set:function(v){this.__wpV=+v;vd.set.call(this,clamp((+v)*window.__wpGain))}});
              Object.defineProperty(P,'muted',{configurable:true,
                get:function(){return bm(this)},
                set:function(v){this.__wpM=!!v;md.set.call(this,window.__wpMuted||!!v)}});
              window.__wpFix=function(){document.querySelectorAll('audio,video').forEach(fix)};
              window.__wpPause=function(){document.querySelectorAll('audio,video').forEach(function(m){
                if(!m.paused){m.__wpWas=1;m.pause()}})};
              window.__wpResume=function(){document.querySelectorAll('audio,video').forEach(function(m){
                if(m.__wpWas){m.__wpWas=0;var r=m.play();if(r&&r.catch)r.catch(function(){})}})};

              var raf=window.requestAnimationFrame.bind(window),
                  caf=window.cancelAnimationFrame.bind(window),
                  n=0,map={},lastT=-1e9,passT=-1;
              window.requestAnimationFrame=function(cb){
                var id=++n;
                function tick(t){
                  var ms=window.__wpFps>0?1000/window.__wpFps:0;
                  if(ms>0&&t!==passT&&t-lastT<ms-2){map[id]=raf(tick);return}
                  delete map[id];passT=t;lastT=t;cb(t);
                }
                map[id]=raf(tick);return id;
              };
              window.cancelAnimationFrame=function(id){
                if(map[id]!==undefined){caf(map[id]);delete map[id]}
              };
            })();
        """.trimIndent()
    }
}
