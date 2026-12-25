package com.example.vrshell

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.*
import android.util.DisplayMetrics
import android.util.Size
import android.view.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import dadb.AdbKeyPair
import dadb.AdbShellResponse
import dadb.Dadb
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.*

// Camera passthrough + hidden virtual screen running real apps, drawn once per eye, driven by head gaze.
class MainActivity : Activity(), SensorEventListener {
    companion object {
        const val W = 1280; const val H = 720; const val DPI = 240
        const val PITCH_SIGN = 1f   // flip to -1f if looking up moves the cursor down
    }
    private val apps = listOf(
        "Chrome" to "com.android.chrome", "YouTube" to "com.google.android.youtube",
        "Play Store" to "com.android.vending", "Photos" to "com.google.android.apps.photos",
        "Gallery" to "com.sec.android.gallery3d", "Back" to "BACK", "Home" to "HOME",
        "Up" to "UP", "Down" to "DOWN")
    private val holders = CopyOnWriteArrayList<SurfaceHolder>()
    private val camHolders = CopyOnWriteArrayList<SurfaceHolder>()
    private val io = Executors.newSingleThreadExecutor()
    private val camHandler by lazy { Handler(HandlerThread("cam").also { it.start() }.looper) }
    private var adb: Dadb? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var camDev: CameraDevice? = null
    private var camId: String? = null
    private var camSize = Size(1280, 960)
    private var camStarting = false
    private var displayId = -1
    private var landmarker: HandLandmarker? = null
    private var handReader: ImageReader? = null
    private var eyeW = 1110; private var eyeH = 1080; private var camH = 832; private var upsideDown = false
    @Volatile private var handX = 0f
    @Volatile private var handY = 0f
    @Volatile private var handPinch = false
    @Volatile private var handSeen = 0L
    private var wasPinch = false; private var pinching = false
    private var px0 = 0f; private var py0 = 0f
    @Volatile private var frame: Bitmap? = null
    @Volatile private var base: FloatArray? = null
    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    @Volatile private var status = "starting..."
    private var sx = 640f; private var sy = 500f
    private var ax = 0f; private var ay = 0f; private var t0 = 0L
    private var armed = true
    @Volatile private var running = true
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 26f; textAlign = Paint.Align.CENTER }
    private val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f; textAlign = Paint.Align.CENTER; setShadowLayer(4f, 0f, 0f, Color.BLACK) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        chooseCamera()
        val dm = DisplayMetrics(); windowManager.defaultDisplay.getRealMetrics(dm)
        eyeW = max(dm.widthPixels, dm.heightPixels) / 2; eyeH = min(dm.widthPixels, dm.heightPixels)
        camH = eyeW * camSize.height / camSize.width
        upsideDown = windowManager.defaultDisplay.rotation == Surface.ROTATION_270
        val row = LinearLayout(this)
        repeat(2) {
            val eye = FrameLayout(this)
            val cam = SurfaceView(this)
            cam.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) { h.setFixedSize(camSize.width, camSize.height); camHolders.add(h); startCamera() }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: SurfaceHolder) { camHolders.remove(h) }
            })
            if (upsideDown) cam.rotation = 180f
            eye.addView(cam, FrameLayout.LayoutParams(-1, eyeW * camSize.height / camSize.width, Gravity.CENTER))
            val ov = SurfaceView(this)
            ov.setZOrderMediaOverlay(true)
            ov.holder.setFormat(PixelFormat.TRANSLUCENT)
            ov.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) { holders.add(h) }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: SurfaceHolder) { holders.remove(h) }
            })
            eye.addView(ov, FrameLayout.LayoutParams(-1, -1))
            row.addView(eye, LinearLayout.LayoutParams(0, -1, 1f))
        }
        setContentView(row)
        startDisplay(); connect(); loadHandModel()
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        sm.registerListener(this, sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR), SensorManager.SENSOR_DELAY_GAME)
        thread { while (running) { tick(); draw(); Thread.sleep(16) } }
    }

    private fun chooseCamera() {
        try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            for (id in cm.cameraIdList) {
                val ch = cm.getCameraCharacteristics(id)
                if (ch.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                camId = id
                val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(SurfaceHolder::class.java)
                camSize = sizes.filter { it.width <= 1280 && it.width * 3 == it.height * 4 }.maxByOrNull { it.width }
                    ?: sizes.filter { it.width <= 1280 }.maxByOrNull { it.width } ?: sizes[0]
                return
            }
        } catch (e: Exception) { status = "camera lookup: ${e.message}" }
    }

    @SuppressLint("MissingPermission")
    private fun startCamera() {
        if (camHolders.size < 2 || camDev != null || camStarting || camId == null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        camStarting = true
        try {
            (getSystemService(CAMERA_SERVICE) as CameraManager).openCamera(camId!!, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    camDev = d
                    val surfaces = camHolders.map { it.surface }.toMutableList()
                    handReader?.close()
                    val hs = handSize()
                    val hr = ImageReader.newInstance(hs.width, hs.height, ImageFormat.YUV_420_888, 2)
                    hr.setOnImageAvailableListener({ r ->
                        val im = r.acquireLatestImage()
                        if (im != null) { try { onHandFrame(im) } catch (e: Exception) { status = "hand: ${e.message}" } finally { im.close() } }
                    }, camHandler)
                    handReader = hr; surfaces.add(hr.surface)
                    d.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            val rq = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            surfaces.forEach { rq.addTarget(it) }
                            rq.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            s.setRepeatingRequest(rq.build(), null, camHandler)
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) { status = "camera session failed" }
                    }, camHandler)
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); camDev = null; camStarting = false }
                override fun onError(d: CameraDevice, e: Int) { d.close(); camDev = null; camStarting = false; status = "camera error $e" }
            }, camHandler)
        } catch (e: Exception) { camStarting = false; status = "camera: ${e.message}" }
    }

    override fun onRequestPermissionsResult(c: Int, perms: Array<out String>, r: IntArray) { startCamera() }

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
            status = "connected, virtual screen $displayId. Hold still on a button."
        } catch (e: Exception) { status = "ADB failed: ${e.message}" }
    }
    private fun sh(c: String): AdbShellResponse? = try { adb?.shell(c) } catch (e: Exception) { status = "shell error: ${e.message}"; null }
    private fun out(r: AdbShellResponse?) = ((r?.output ?: "") + (r?.errorOutput ?: "")).replace("\n", " ").trim().take(80)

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
        val t = SystemClock.uptimeMillis()
        if (t - handSeen < 300) {
            sx += (handX - sx) * .5f; sy += (handY - sy) * .5f
            armed = false; pinching = handPinch
            if (handPinch && !wasPinch) { px0 = sx; py0 = sy }
            if (!handPinch && wasPinch) {
                if (hypot(sx - px0, sy - py0) > 70) swipe(px0, py0, sx, sy) else fire(px0, py0)
            }
            wasPinch = handPinch
            return
        }
        wasPinch = false; pinching = false
        val tx = (640 + yaw / 35f * 640).coerceIn(0f, 1280f)
        val ty = (500 - PITCH_SIGN * pitch / 25f * 500).coerceIn(0f, 1000f)
        sx += (tx - sx) * .25f; sy += (ty - sy) * .25f
        val now = SystemClock.uptimeMillis()
        if (hypot(sx - ax, sy - ay) > 40) { ax = sx; ay = sy; t0 = now; armed = true }
        if (armed && now - t0 > 1200) { armed = false; fire(sx, sy) }
    }

    // Scene is 1280x1000: the phone screen sits at y 100..820, the app bar at y 850..940.
    private fun fire(x: Float, y: Float) {
        val id = displayId
        if (y in 100f..820f) {
            val dx = x.toInt(); val dy = (y - 100).toInt()
            io.execute { val r = sh("input -d $id tap $dx $dy"); status = "tap $dx,$dy ${out(r)}" }
        } else if (y in 850f..940f) {
            val a = apps[(x / (1280f / apps.size)).toInt().coerceIn(0, apps.size - 1)]
            io.execute {
                when (a.second) {
                    "BACK" -> sh("input -d $id keyevent 4")
                    "HOME" -> sh("input -d $id keyevent 3")
                    "UP" -> sh("input -d $id swipe 640 250 640 550 300")
                    "DOWN" -> sh("input -d $id swipe 640 550 640 250 300")
                    else -> launch(a.second)
                }
            }
        }
    }

    private fun launch(pkg: String) {
        val id = displayId
        val r = sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $pkg")
        val comp = (r?.output ?: "").trim().lines().lastOrNull()?.trim() ?: ""
        if (!comp.contains("/")) { status = "$pkg not found on this phone"; return }
        val o = sh("am start --display $id -n $comp")
        status = "open $comp: ${out(o)}"
    }

    private fun handSize(): Size {
        val cm = getSystemService(CAMERA_SERVICE) as CameraManager
        val sizes = cm.getCameraCharacteristics(camId!!).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            .getOutputSizes(ImageFormat.YUV_420_888)
        return sizes.filter { it.width <= 800 && it.width * camSize.height == it.height * camSize.width }.maxByOrNull { it.width }
            ?: sizes.filter { it.width <= 800 }.maxByOrNull { it.width } ?: sizes.last()
    }

    private fun loadHandModel() = thread {
        try {
            landmarker = HandLandmarker.createFromOptions(this, HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                .setRunningMode(RunningMode.VIDEO).setNumHands(1).build())
        } catch (e: Exception) { status = "hand model: ${e.message}" }
    }

    // YUV camera frame -> small RGB bitmap (half size) for the hand tracker.
    private fun yuvToBitmap(img: Image): Bitmap {
        val w = img.width / 2; val h = img.height / 2
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
        val px = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val y = yb.get(j * 2 * yP.rowStride + i * 2 * yP.pixelStride).toInt() and 0xFF
            val u = (ub.get(j * uP.rowStride + i * uP.pixelStride).toInt() and 0xFF) - 128
            val v = (vb.get(j * vP.rowStride + i * vP.pixelStride).toInt() and 0xFF) - 128
            val r = (y + 1.402f * v).toInt().coerceIn(0, 255)
            val g = (y - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
            val b = (y + 1.772f * u).toInt().coerceIn(0, 255)
            px[j * w + i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun onHandFrame(img: Image) {
        val lm = landmarker ?: return
        val res = lm.detectForVideo(BitmapImageBuilder(yuvToBitmap(img)).build(), SystemClock.uptimeMillis())
        val l = res.landmarks()
        if (l.isEmpty()) return
        val pts = l[0]
        val ar = camSize.width.toFloat() / camSize.height
        fun d(a: Int, b: Int) = hypot((pts[a].x() - pts[b].x()) * ar, pts[a].y() - pts[b].y())
        var u = pts[8].x(); var v = pts[8].y()
        if (upsideDown) { u = 1 - u; v = 1 - v }
        val ex = u * eyeW; val ey = (eyeH - camH) / 2f + v * camH
        val s = min(eyeW / 1280f, eyeH / 1000f)
        handX = (ex - (eyeW - 1280 * s) / 2f) / s; handY = (ey - (eyeH - 1000 * s) / 2f) / s
        handPinch = d(4, 8) < d(0, 9) * (if (handPinch) .55f else .38f)
        if (handSeen == 0L) status = "hand found: pinch thumb and index to tap"
        handSeen = SystemClock.uptimeMillis()
    }

    private fun swipe(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (y0 !in 100f..820f) return
        val id = displayId
        io.execute { sh("input -d $id swipe ${x0.toInt()} ${(y0 - 100).toInt()} ${x1.toInt()} ${(y1 - 100).toInt()} 300") }
    }

    private fun draw() {
        val bmp = frame
        val prog = if (armed) ((SystemClock.uptimeMillis() - t0) / 1200f).coerceIn(0f, 1f) else 0f
        for (h in holders) {
            val c = (try { h.lockCanvas() } catch (e: Exception) { null }) ?: continue
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            val s = min(c.width / 1280f, c.height / 1000f)
            c.translate((c.width - 1280 * s) / 2, (c.height - 1000 * s) / 2); c.scale(s, s)
            p.style = Paint.Style.FILL
            if (bmp != null) c.drawBitmap(bmp, Rect(0, 0, W, H), RectF(0f, 100f, 1280f, 820f), null)
            else { p.color = Color.argb(110, 0, 0, 0); c.drawRect(0f, 100f, 1280f, 820f, p) }
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = Color.argb(160, 92, 225, 230)
            c.drawRect(0f, 100f, 1280f, 820f, p)
            c.drawText(status.take(80), 640f, 70f, sp)
            val bw = 1280f / apps.size
            apps.forEachIndexed { i, a ->
                p.style = Paint.Style.FILL; p.color = Color.argb(230, 28, 34, 46)
                c.drawRoundRect(i * bw + 4, 850f, (i + 1) * bw - 4, 940f, 20f, 20f, p)
                c.drawText(a.first, i * bw + bw / 2, 904f, tp)
            }
            p.color = if (pinching) Color.WHITE else Color.rgb(92, 225, 230); p.style = Paint.Style.FILL; c.drawCircle(sx, sy, if (pinching) 7f else 10f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 6f
            c.drawArc(sx - 24, sy - 24, sx + 24, sy + 24, -90f, 360f * prog, false, p)
            h.unlockCanvasAndPost(c)
        }
    }

    override fun onDestroy() { running = false; camDev?.close(); landmarker?.close(); handReader?.close(); vd?.release(); reader?.close(); super.onDestroy() }
}
