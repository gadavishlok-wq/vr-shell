package com.example.vrshell

import android.app.Activity
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.*
import android.view.*
import android.widget.LinearLayout
import android.widget.Toast
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.*

// Hidden virtual screen -> real apps -> drawn twice (one per eye) -> head-gaze cursor -> taps via local adb.
class MainActivity : Activity(), SensorEventListener {
    companion object {
        const val W = 1280; const val H = 720; const val DPI = 240
        const val PITCH_SIGN = 1f   // flip to -1f if looking up moves the cursor down
    }
    private val apps = listOf(
        "Chrome" to "com.android.chrome", "YouTube" to "com.google.android.youtube",
        "Play Store" to "com.android.vending", "Photos" to "com.google.android.apps.photos",
        "Gallery" to "com.sec.android.gallery3d", "Back" to "BACK", "Home" to "HOME")
    private val holders = CopyOnWriteArrayList<SurfaceHolder>()
    private val io = Executors.newSingleThreadExecutor()
    private var adb: Dadb? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var displayId = -1
    @Volatile private var frame: Bitmap? = null
    @Volatile private var base: FloatArray? = null
    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    private var sx = 640f; private var sy = 500f
    private var ax = 0f; private var ay = 0f; private var t0 = 0L
    @Volatile private var running = true
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 30f; textAlign = Paint.Align.CENTER }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val row = LinearLayout(this)
        repeat(2) {
            val sv = SurfaceView(this)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) { holders.add(h) }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: SurfaceHolder) { holders.remove(h) }
            })
            row.addView(sv, LinearLayout.LayoutParams(0, -1, 1f))
        }
        setContentView(row)
        startDisplay(); connect()
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        sm.registerListener(this, sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR), SensorManager.SENSOR_DELAY_GAME)
        thread { while (running) { tick(); draw(); Thread.sleep(16) } }
    }

    private fun startDisplay() {
        val r = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2)
        val ht = HandlerThread("img").also { it.start() }
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            val pl = img.planes[0]; val w = pl.rowStride / 4
            var f = frame
            if (f == null || f.width != w) { f = Bitmap.createBitmap(w, H, Bitmap.Config.ARGB_8888); frame = f }
            f!!.copyPixelsFromBuffer(pl.buffer); img.close()
        }, Handler(ht.looper))
        reader = r
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        vd = dm.createVirtualDisplay("vrshell", W, H, DPI, r.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
        displayId = vd!!.display.displayId
    }

    private fun connect() = thread {
        try {
            val priv = File(filesDir, "adbkey"); val pub = File(filesDir, "adbkey.pub")
            if (!priv.exists()) AdbKeyPair.generate(priv, pub)
            adb = Dadb.create("localhost", 5555, AdbKeyPair.read(priv, pub))
            sh("settings put global force_resizable_activities 1")
            sh("settings put global enable_freeform_support 1")
            toast("Connected. Look at a button and hold still.")
        } catch (e: Exception) { toast("ADB failed: ${e.message}") }
    }
    private fun sh(c: String) = try { adb?.shell(c) } catch (e: Exception) { null }
    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }

    override fun onSensorChanged(e: SensorEvent) {
        val m = FloatArray(9); SensorManager.getRotationMatrixFromVector(m, e.values)
        val o = FloatArray(9)
        if (windowManager.defaultDisplay.rotation == Surface.ROTATION_270)
            SensorManager.remapCoordinateSystem(m, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, o)
        else SensorManager.remapCoordinateSystem(m, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, o)
        val v = FloatArray(3); SensorManager.getOrientation(o, v)
        if (base == null) base = v.clone()
        var dy = Math.toDegrees((v[0] - base!![0]).toDouble()).toFloat()
        if (dy > 180) dy -= 360; if (dy < -180) dy += 360
        yaw = dy; pitch = Math.toDegrees((v[1] - base!![1]).toDouble()).toFloat()
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    // Volume keys re-centre the view.
    override fun onKeyDown(k: Int, e: KeyEvent?): Boolean {
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) { base = null; return true }
        return super.onKeyDown(k, e)
    }

    private fun tick() {
        val tx = (640 + yaw / 35f * 640).coerceIn(0f, 1280f)
        val ty = (500 - PITCH_SIGN * pitch / 25f * 500).coerceIn(0f, 1000f)
        sx += (tx - sx) * .25f; sy += (ty - sy) * .25f
        val now = SystemClock.uptimeMillis()
        if (hypot(sx - ax, sy - ay) > 40) { ax = sx; ay = sy; t0 = now }
        if (now - t0 > 1200) { fire(sx, sy); t0 = now + 1000 }
    }

    // Scene is 1280x1000: the phone screen sits at y 100..820, the app bar at y 850..940.
    private fun fire(x: Float, y: Float) {
        val id = displayId
        if (y in 100f..820f) {
            val dx = x.toInt(); val dy = (y - 100).toInt()
            io.execute { sh("input -d $id tap $dx $dy") }
        } else if (y in 850f..940f) {
            val a = apps[(x / (1280f / apps.size)).toInt().coerceIn(0, apps.size - 1)]
            io.execute {
                when (a.second) {
                    "BACK" -> sh("input -d $id keyevent 4")
                    "HOME" -> sh("input -d $id keyevent 3")
                    else -> sh("am start --display $id -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${a.second}")
                }
            }
        }
    }

    private fun draw() {
        val bmp = frame
        val prog = ((SystemClock.uptimeMillis() - t0) / 1200f).coerceIn(0f, 1f)
        for (h in holders) {
            val c = h.lockCanvas() ?: continue
            c.drawColor(Color.BLACK)
            val s = min(c.width / 1280f, c.height / 1000f)
            c.translate((c.width - 1280 * s) / 2, (c.height - 1000 * s) / 2); c.scale(s, s)
            if (bmp != null) c.drawBitmap(bmp, Rect(0, 0, W, H), RectF(0f, 100f, 1280f, 820f), null)
            val bw = 1280f / apps.size
            apps.forEachIndexed { i, a ->
                p.style = Paint.Style.FILL; p.color = Color.argb(230, 28, 34, 46)
                c.drawRoundRect(i * bw + 6, 850f, (i + 1) * bw - 6, 940f, 20f, 20f, p)
                c.drawText(a.first, i * bw + bw / 2, 906f, tp)
            }
            p.color = Color.rgb(92, 225, 230); p.style = Paint.Style.FILL; c.drawCircle(sx, sy, 10f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 6f
            c.drawArc(sx - 24, sy - 24, sx + 24, sy + 24, -90f, 360f * prog, false, p)
            h.unlockCanvasAndPost(c)
        }
    }

    override fun onDestroy() { running = false; vd?.release(); reader?.close(); super.onDestroy() }
}
