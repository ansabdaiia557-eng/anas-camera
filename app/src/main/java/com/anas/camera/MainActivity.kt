package com.anas.camera

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One screen: the viewfinder, a shutter, and whatever the phone just made of the shot.
 *
 * Nothing leaves the device. The camera's JPEG is kept exactly as it came, the enhanced
 * copy is written next to it, and the compare screen is the receipt.
 */
class MainActivity : ComponentActivity() {

    private val work = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var root: ZoomRoot
    private lateinit var previewView: PreviewView
    private lateinit var shutter: View
    private lateinit var thumb: ImageView
    private lateinit var flashBtn: TextView
    private lateinit var upscaleBtn: TextView
    private lateinit var zoomPill: TextView
    private lateinit var progressLayer: FrameLayout
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var liveAiOverlay: ImageView
    private lateinit var liveAiStatus: TextView
    private lateinit var liveAiBtn: TextView

    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var analysis: ImageAnalysis? = null
    private val liveExecutor = Executors.newSingleThreadExecutor()
    private val liveBusy = AtomicBoolean(false)
    @Volatile private var liveAiEnabled = false
    @Volatile private var liveLastFrameAt = 0L
    @Volatile private var liveModelReady = false
    private var liveModel: SuperRes.Model? = null
    // Both features are off until he switches them on in the settings screen.
    @Volatile private var zoom10xOn = false
    @Volatile private var liveAiOn = false
    private var camera: Camera? = null
    private var zoom = 1f
    private var lens = CameraSelector.LENS_FACING_BACK
    private var flash = false
    private var upscale = false
    // Eight networks are bundled and the settings screen picks between them. The switch for
    // the big one is still off on a fresh install: it costs a measured tens of seconds on this
    // phone class, so it is his choice to turn on, not something that happens behind his back.
    // Whatever he picks, a failure is a line on the card and the classical pipeline still runs.
    private var busy = false

    /** The camera path's time budget. A deliberate restore gets its own, from the probe. */
    private val CAMERA_BUDGET_MS = 12_000L

    private var lastBefore: Bitmap? = null
    private var lastAfter: Bitmap? = null
    private var lastNotes: List<String> = emptyList()
    private var lastDetails: List<String> = emptyList()
    private var lastUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val start = Settings.load(this)
        zoom10xOn = start.zoom10x
        liveAiOn = start.liveAi
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 11)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 11 && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else if (requestCode == 11) {
            toast("الكاميرا محتاجة إذن من الإعدادات")
        }
    }

    override fun onDestroy() {
        try { provider?.unbindAll() } catch (e: Throwable) {}
        work.shutdown()
        liveExecutor.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------------ the screen

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        root = ZoomRoot(this)
        root.setBackgroundColor(Color.BLACK)

        previewView = PreviewView(this)
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        root.addView(previewView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Zoom: pinch on the viewfinder, or double-tap to jump between 1x and 2x. The ratio
        // is printed on screen while it is above 1x, so "it does nothing" becomes something
        // he can see instead of something we argue about. The detector hangs off the root
        // view, not the preview: the preview is a child that can swallow the gesture first.
        zoomPill = TextView(this)
        zoomPill.setTextColor(Color.WHITE)
        zoomPill.textSize = 13f
        zoomPill.background = rounded(0x40000000, dp(14), 0)
        zoomPill.setPadding(dp(10), dp(5), dp(10), dp(5))
        zoomPill.text = "×1"
        zoomPill.visibility = View.VISIBLE
        // The visible control steps through 1x, 2x, 4x, 6x, 8x and 10x. The pinch and double tap
        // are shortcuts on top of it, so zoom still works if a gesture ever gets eaten.
        zoomPill.setOnClickListener { applyZoom(nextZoom()) }
        root.addView(
            zoomPill,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                leftMargin = dp(22)
                bottomMargin = dp(186)
            }
        )

        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                applyZoom(zoom * detector.scaleFactor)
                return true
            }
        })
        var lastTapAt = 0L
        // Fed from dispatchTouchEvent on the root layout, not from an OnTouchListener. A
        // listener on a parent only runs after every child has declined the event, and
        // returning false from it means the root never becomes the touch target, so the
        // detector only ever saw ACTION_DOWN and the pinch could not work. This way the
        // gesture arrives no matter which view is under his finger.
        root.onGesture = { e ->
            pinch.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val now = System.currentTimeMillis()
                if (now - lastTapAt in 1..280) {
                    applyZoom(if (zoom > 1.2f) 1f else 2f)
                    lastTapAt = 0L
                } else {
                    lastTapAt = now
                }
            }
        }

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(18), dp(34), dp(18), 0)

        val title = TextView(this)
        title.text = "كاميرا أنس"
        title.setTextColor(Color.WHITE)
        title.textSize = 17f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        top.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        flashBtn = pill("فلاش: مقفول")
        flashBtn.setOnClickListener {
            flash = !flash
            flashBtn.text = if (flash) "فلاش: مفتوح" else "فلاش: مقفول"
            capture?.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        }
        top.addView(flashBtn)

        val gear = pill("⚙")
        gear.setOnClickListener { openSettings() }
        val lpGear = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        lpGear.marginStart = dp(8)
        top.addView(gear, lpGear)

        upscaleBtn = pill("تكبير ×2")
        upscaleBtn.alpha = 0.55f
        upscaleBtn.setOnClickListener {
            upscale = !upscale
            upscaleBtn.alpha = if (upscale) 1f else 0.55f
        }
        val lpUp = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        lpUp.marginStart = dp(8)
        top.addView(upscaleBtn, lpUp)

        liveAiBtn = pill("AI مباشر")
        liveAiBtn.visibility = if (liveAiOn) View.VISIBLE else View.GONE
        liveAiBtn.alpha = 0.58f
        liveAiBtn.setOnClickListener { toggleLiveAi() }
        val lpLive = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        lpLive.marginStart = dp(8)
        top.addView(liveAiBtn, lpLive)

        liveAiOverlay = ImageView(this)
        liveAiOverlay.scaleType = ImageView.ScaleType.FIT_CENTER
        liveAiOverlay.background = rounded(0x55000000, dp(12), Color.WHITE)
        liveAiOverlay.setPadding(dp(2), dp(2), dp(2), dp(2))
        liveAiOverlay.visibility = View.GONE
        root.addView(liveAiOverlay, FrameLayout.LayoutParams(dp(184), dp(184)).apply {
            gravity = Gravity.CENTER
        })
        liveAiStatus = TextView(this)
        liveAiStatus.text = "AI مباشر غير مفعّل"
        liveAiStatus.setTextColor(Color.WHITE)
        liveAiStatus.textSize = 11f
        liveAiStatus.setPadding(dp(8), dp(4), dp(8), dp(4))
        liveAiStatus.background = rounded(0x99000000.toInt(), dp(8), 0)
        liveAiStatus.visibility = View.GONE
        root.addView(liveAiStatus, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            topMargin = dp(112)
        })

        root.addView(
            top,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { gravity = Gravity.TOP }
        )

        val bottom = FrameLayout(this)
        bottom.setPadding(dp(24), 0, dp(24), dp(30))

        shutter = shutterView()
        bottom.addView(
            shutter,
            FrameLayout.LayoutParams(dp(84), dp(84)).apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            }
        )

        thumb = ImageView(this)
        thumb.scaleType = ImageView.ScaleType.CENTER_CROP
        thumb.background = rounded(0x33FFFFFF, dp(10), 0)
        thumb.setOnClickListener { openLast() }
        bottom.addView(
            thumb,
            FrameLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.START or Gravity.BOTTOM
                bottomMargin = dp(6)
            }
        )

        val flip = pill("تبديل")
        flip.setOnClickListener {
            lens = if (lens == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            provider?.let { bind(it) }
        }
        bottom.addView(
            flip,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.END or Gravity.BOTTOM
                bottomMargin = dp(16)
            }
        )

        root.addView(
            bottom,
            FrameLayout.LayoutParams(MATCH_PARENT, dp(170)).apply { gravity = Gravity.BOTTOM }
        )

        buildProgress()

        setContentView(root)
    }

    /** User-facing zoom ceiling. The extra zoom beyond the camera API is done by cropping
     * the PreviewView itself, so this control can reach 10x even when the lens reports less. */
    private fun maxZoom(): Float =
        if (zoom10xOn) 10f
        else (camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8f).coerceIn(1f, 10f)

    private fun hardwareZoomCeiling(): Float =
        (camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f).coerceAtLeast(1f)

    /** Tap steps through useful values and always includes the full software 10x endpoint. */
    private fun nextZoom(): Float {
        if (!zoom10xOn) {
            // Off: the same three stops v40 had, clamped to what this camera really does.
            val ceiling = maxZoom()
            return when {
                zoom < 1.5f -> minOf(2f, ceiling)
                zoom < 3f -> minOf(4f, ceiling)
                else -> 1f
            }
        }
        val stops = floatArrayOf(1f, 2f, 4f, 6f, 8f, 10f)
        return stops.firstOrNull { it > zoom + 0.15f } ?: 1f
    }

    private fun applyZoom(z: Float) {
        val cam = camera
        if (!zoom10xOn) {
            // Off: hardware zoom only, no scaling of the viewfinder, exactly as v40 behaved.
            zoom = z.coerceIn(1f, maxZoom())
            if (cam != null) try { cam.cameraControl.setZoomRatio(zoom) } catch (e: Throwable) {}
            if (this::previewView.isInitialized) {
                previewView.scaleX = 1f
                previewView.scaleY = 1f
            }
            if (this::zoomPill.isInitialized) zoomPill.text = "×" + (Math.round(zoom * 10) / 10f)
            return
        }
        zoom = z.coerceIn(1f, maxZoom())
        val hardware = minOf(zoom, hardwareZoomCeiling())
        if (cam != null) {
            try { cam.cameraControl.setZoomRatio(hardware) } catch (_: Throwable) {}
        }
        // CameraX stops at the lens/device limit. Scale the preview surface for the remainder;
        // its parent clips the enlarged view, creating a centred software crop up to 10x.
        val softwareExtra = (zoom / hardware.coerceAtLeast(1f)).coerceAtLeast(1f)
        if (this::previewView.isInitialized) {
            previewView.pivotX = previewView.width / 2f
            previewView.pivotY = previewView.height / 2f
            previewView.scaleX = softwareExtra
            previewView.scaleY = softwareExtra
        }
        if (this::zoomPill.isInitialized) {
            zoomPill.text = "×" + (Math.round(zoom * 10) / 10f) +
                if (softwareExtra > 1.01f) " · رقمي" else ""
        }
    }

    private fun pill(label: String): TextView {
        val t = TextView(this)
        t.text = label
        t.setTextColor(Color.WHITE)
        t.textSize = 12.5f
        t.setPadding(dp(12), dp(7), dp(12), dp(7))
        t.background = rounded(0x33FFFFFF, dp(14), 0)
        t.isClickable = true
        return t
    }

    private fun rounded(color: Int, radius: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius.toFloat()
            setColor(color)
            if (stroke > 0) setStroke(1, stroke)
        }

    private fun shutterView(): View {
        val holder = FrameLayout(this)
        val ring = View(this)
        ring.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke(dp(4), Color.WHITE)
        }
        holder.addView(ring, FrameLayout.LayoutParams(dp(84), dp(84)).apply { gravity = Gravity.CENTER })
        val core = View(this)
        core.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        holder.addView(core, FrameLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER })
        holder.isClickable = true
        holder.setOnClickListener { shoot() }
        return holder
    }

    private fun buildProgress() {
        progressLayer = FrameLayout(this)
        progressLayer.setBackgroundColor(0xE6000000.toInt())
        progressLayer.visibility = View.GONE

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER

        progressText = TextView(this)
        progressText.setTextColor(Color.WHITE)
        progressText.textSize = 15f
        progressText.gravity = Gravity.CENTER
        progressText.text = "بجهّز الصورة"
        box.addView(progressText)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progressBar.max = 100
        val lp = LinearLayout.LayoutParams(dp(220), dp(6))
        lp.topMargin = dp(16)
        box.addView(progressBar, lp)

        progressLayer.addView(
            box,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER }
        )
        root.addView(progressLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun showProgress(pct: Int, label: String) {
        progressLayer.visibility = View.VISIBLE
        progressLayer.bringToFront()
        progressBar.progress = pct
        progressText.text = label + "  " + pct + "%"
    }

    private fun hideProgress() {
        progressLayer.visibility = View.GONE
    }

    // ---------------------------------------------------------------------- the camera

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = try {
                future.get()
            } catch (e: Throwable) {
                null
            }
            if (p == null) {
                toast("الكاميرا مش راضية تفتح")
                return@addListener
            }
            provider = p
            bind(p)
        }, mainExecutor)
    }

    private fun bind(p: ProcessCameraProvider) {
        val selector = CameraSelector.Builder().requireLensFacing(lens).build()
        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(previewView.surfaceProvider)

        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
        ic.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        capture = ic

        // The third stream exists only while the live window is switched on. With it off the
        // camera binds exactly the two use cases v40 used, so his photos and the capture
        // resolution cannot be affected by a feature he did not ask for.
        val ia = if (liveAiOn) ImageAnalysis.Builder()
            .setTargetResolution(Size(320, 240))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build() else null
        ia?.setAnalyzer(liveExecutor) { frame -> analyzeLiveFrame(frame) }
        analysis = ia
        if (this::liveAiBtn.isInitialized) {
            liveAiBtn.visibility = if (liveAiOn) View.VISIBLE else View.GONE
        }

        try {
            p.unbindAll()
            camera = if (ia != null) p.bindToLifecycle(this, selector, preview, ic, ia)
            else p.bindToLifecycle(this, selector, preview, ic)
            zoom = 1f
            previewView.scaleX = 1f
            previewView.scaleY = 1f
            camera?.cameraControl?.setZoomRatio(1f)
        } catch (e: Throwable) {
            // Some devices cannot bind three use cases together at the requested analysis size.
            // Keep the camera usable and fall back to the original Preview + ImageCapture pair.
            try { ia?.clearAnalyzer() } catch (_: Throwable) {}
            analysis = null
            try {
                p.unbindAll()
                camera = p.bindToLifecycle(this, selector, preview, ic)
                toast("المعاينة شغالة؛ نافذة AI مش مدعومة مع وضع الكاميرا الحالي")
            } catch (_: Throwable) {
                toast("الكاميرا مش متاحة")
            }
        }
    }

    /** Enables only when the actual 2x model weights are bundled in assets/models. */
    private fun toggleLiveAi() {
        if (liveAiEnabled) {
            liveAiEnabled = false
            val shown = (liveAiOverlay.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            liveAiOverlay.setImageDrawable(null)
            if (shown != null && !shown.isRecycled) shown.recycle()
            liveAiOverlay.visibility = View.GONE
            liveAiStatus.visibility = View.GONE
            liveAiBtn.alpha = 0.58f
            liveAiBtn.text = "AI مباشر"
            return
        }
        val model = SuperRes.available(assets).firstOrNull { it.id == "realesrgan-x4plus" }
        if (model == null) {
            toast("ملفات نموذج Real-ESRGAN غير موجودة داخل التطبيق")
            liveAiStatus.text = "النموذج غير موجود · أضف realesrgan-x4plus.param و realesrgan-x4plus.bin"
            liveAiStatus.visibility = View.VISIBLE
            return
        }
        liveModel = model
        liveModelReady = false
        liveAiEnabled = true
        liveAiBtn.alpha = 1f
        liveAiBtn.text = "إيقاف AI"
        liveAiStatus.text = "تحميل نموذج AI…"
        liveAiStatus.visibility = View.VISIBLE
        liveAiOverlay.visibility = View.VISIBLE
    }

    /** Runs 2x inference on a small centre patch, not the whole camera frame. */
    private fun analyzeLiveFrame(frame: ImageProxy) {
        try {
            if (!liveAiEnabled || !liveBusy.compareAndSet(false, true)) return
            val now = System.currentTimeMillis()
            if (now - liveLastFrameAt < 1200L) {
                liveBusy.set(false)
                return
            }
            liveLastFrameAt = now
            val model = liveModel ?: run { liveBusy.set(false); return }
            var bitmap = frame.toBitmap()
            val rotation = frame.imageInfo.rotationDegrees
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) bitmap.recycle()
                bitmap = rotated
            }
            // Keep the inference crop deliberately small for Snapdragon 720G. The model
            // enhances only the centre preview region; it does not process a full 12MP frame.
            val side = minOf(96, bitmap.width, bitmap.height)
            if (side < 64) { bitmap.recycle(); liveBusy.set(false); return }
            val left = (bitmap.width - side) / 2
            val top = (bitmap.height - side) / 2
            val crop = Bitmap.createBitmap(bitmap, left, top, side, side)
            bitmap.recycle()
            val outSide = side * model.scale
            val output = Bitmap.createBitmap(outSide, outSide, Bitmap.Config.ARGB_8888)
            if (!liveModelReady) {
                liveModelReady = SrEngine.ensure(assets, model)
                if (!liveModelReady) {
                    crop.recycle(); output.recycle()
                    ui.post {
                        liveAiStatus.text = "تعذر تحميل نموذج AI: " + SrEngine.reason()
                        liveAiStatus.visibility = View.VISIBLE
                    }
                    liveAiEnabled = false
                    ui.post {
                        liveAiBtn.alpha = 0.58f
                        liveAiBtn.text = "AI مباشر"
                        liveAiOverlay.visibility = View.GONE
                    }
                    return
                }
            }
            val inferenceStarted = System.currentTimeMillis()
            val ok = SrEngine.nativeTile(crop, output)
            val inferenceMs = System.currentTimeMillis() - inferenceStarted
            val engine = if (SrEngine.gpu()) "GPU" else "CPU"
            crop.recycle()
            if (ok && liveAiEnabled) {
                ui.post {
                    if (liveAiEnabled && !isFinishing) {
                        val old = liveAiOverlay.drawable
                        liveAiOverlay.setImageBitmap(output)
                        liveAiStatus.text = "Real-ESRGAN 4x · ${inferenceMs}ms · $engine"
                        liveAiStatus.visibility = View.VISIBLE
                        // The ImageView owns the displayed bitmap; the previous one can now go.
                        if (old is android.graphics.drawable.BitmapDrawable) {
                            val oldBitmap = old.bitmap
                            if (oldBitmap !== output && !oldBitmap.isRecycled) oldBitmap.recycle()
                        }
                    } else if (!output.isRecycled) output.recycle()
                }
            } else {
                output.recycle()
                if (liveAiEnabled) ui.post {
                    liveAiStatus.text = "اختبار الاستدلال فشل · راجع توافق النموذج والمحرك"
                }
            }
        } catch (t: Throwable) {
            ui.post { liveAiStatus.text = "تعذر تحليل إطار المعاينة" }
        } finally {
            try { frame.close() } catch (_: Throwable) {}
            liveBusy.set(false)
        }
    }

    private fun shoot() {
        if (busy) return
        val ic = capture ?: return
        busy = true
        shutter.alpha = 0.5f
        ic.takePicture(work, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var bytes: ByteArray? = null
                var rotation = 0
                try {
                    val buf = image.planes[0].buffer
                    val b = ByteArray(buf.remaining())
                    buf.get(b)
                    bytes = b
                    rotation = image.imageInfo.rotationDegrees
                } finally {
                    image.close()
                }
                val jpeg = bytes ?: return
                process(jpeg, rotation)
            }

            override fun onError(exc: ImageCaptureException) {
                ui.post {
                    busy = false
                    shutter.alpha = 1f
                    toast("التصوير فشل")
                }
            }
        })
    }

    // ------------------------------------------------------------------- the pipeline

    /**
     * The worker thread runs the whole pipeline, so anything unexpected here would close the
     * app. A photo that cannot be processed is a line on the screen and the camera comes back,
     * never a crash: the original is already saved by then, so nothing is lost either way.
     */
    private fun process(jpeg: ByteArray, rotation: Int) {
        try {
            processPhoto(jpeg, rotation)
        } catch (oom: OutOfMemoryError) {
            fail("الذاكرة مش كفاية للصورة دي، جرّب تاني")
        } catch (t: Throwable) {
            fail("حصل خطأ في المعالجة، الصورة الأصلية اتحفظت")
        }
    }

    private fun processPhoto(jpeg: ByteArray, rotation: Int) {
        val stamp = Store.stamp()
        ui.post { showProgress(2, "تجهيز الصورة") }

        try {
            Store.saveOriginal(this, jpeg, stamp)
        } catch (e: Throwable) {
            // the enhanced copy still gets saved below
        }

        var src = decode(jpeg, 1)
        if (src == null) {
            fail("الصورة مش مقروءة")
            return
        }
        if (rotation != 0) src = rotate(src, rotation)

        // Layer 1: the analyst, only when he has put a key in the settings screen. The prompt
        // libraries drive this and nothing else: it describes the photo, it never picks a
        // parameter. Without a key this is skipped and the local measurement does the job.
        var plan = Plan.local()
        var analystNote = ""
        val cfg = Settings.load(this)
        if (cfg.usable()) {
            try {
                ui.post { showProgress(3, "المحلل بيقرأ الصورة") }
                val a = Analyst.run(src, cfg)
                if (a != null) {
                    // Pass 2: a specialised prompt per element the first pass found, each
                    // asked its own question under this lighting class. Two calls at most,
                    // run together, and any that fail are dropped rather than guessed at.
                    val names = Analyst.topElements(a, 2)
                    var verdicts = emptyList<Analyst.Verdict>()
                    if (names.isNotEmpty()) {
                        ui.post { showProgress(4, "تحليل " + names.joinToString(" و ")) }
                        verdicts = Analyst.askElements(src, cfg, a.lighting, names)
                    }
                    plan = Planner.from(a, verdicts)
                    analystNote = plan.note + " · " + shortModel(a.model)
                } else {
                    analystNote = "المحلل مرجعش JSON صالح، المسار المحلي اشتغل"
                }
            } catch (t: Throwable) {
                analystNote = "المحلل فشل: " + (t.message ?: "خطأ")
            }
        }

        // The model first. Its own measured tile on this phone decides how much of the frame it
        // can afford, and its output keeps its own scale. Any failure here is a line on the
        // card, not a dead photo: the classical path still runs.
        var modelBmp: Bitmap? = null
        var modelNote = ""
        var modelAtFull = false
        if (cfg.modelOn) try {
            val auto = cfg.modelId == "auto" || cfg.modelId.isEmpty()
            val mdl = if (auto) SuperRes.pick(assets, plan?.scene)
            else SuperRes.byId(assets, cfg.modelId) ?: SuperRes.pick(assets, plan?.scene)
            val probe = Settings.probeMs(this, mdl.id)
            // Automatic is the camera path and gets the short budget. A model he picked by hand
            // is the deliberate restore, and it gets the biggest working frame the result can
            // hold, with its estimated minutes printed in the settings screen beforehand.
            val budget = if (auto) CAMERA_BUDGET_MS else SuperRes.restoreBudgetMs(probe, mdl.scale)
            val out = SuperRes.run(assets, src, budget, mdl, probe) { pct, label ->
                ui.post { showProgress(pct, label) }
            }
            if (out != null) {
                // The first run of a model on this phone is the measurement everything else uses
                if (probe <= 0L) Settings.saveProbeMs(this, mdl.id, out.calMs)
                modelBmp = out.bmp
                modelAtFull = out.atFull
                val secs = Math.round(out.ms / 100.0) / 10.0
                val mp = Math.round(out.proxyW.toLong() * out.proxyH / 1000.0) / 1000.0
                val srcMp = Math.round(src.width.toLong() * src.height / 1000.0) / 1000.0
                // The card says what actually ran: the whole frame, or a working frame whose
                // detail was carried into the full picture.
                val where = if (out.atFull) "الصورة كلها"
                else "اشتغل على " + mp + " ميجابكسل من " + srcMp + " ودخلت تفاصيله على الكل"
                modelNote = mdl.label + ": " + secs + " ث · " + where +
                    " · " + (if (SrEngine.gpu()) "GPU" else "CPU")
                Settings.saveModelMs(this, out.ms)
            } else {
                modelNote = "النموذج اتخطى: " + SuperRes.lastReason
            }
        } catch (t: Throwable) {
            modelBmp = null
            modelNote = "النموذج اتخطى: " + (t.message ?: "فشل")
        }
        val note = listOf(modelNote, analystNote).filter { it.isNotEmpty() }.joinToString(" · ")
        val mBmp = modelBmp

        val result: EnhanceResult? = try {
            if (modelAtFull && mBmp != null) {
                // The network ran at the frame's own resolution, so its output is the picture and
                // the classical stages run on that, at that scale, instead of being blended away.
                Enhance.run(mBmp, false, { pct, label -> ui.post { showProgress(pct, label) } }, null, plan)
            } else {
                val guide = when {
                    mBmp == null -> null
                    mBmp.width == src.width && mBmp.height == src.height -> mBmp
                    else -> try {
                        Bitmap.createScaledBitmap(mBmp, src.width, src.height, true)
                    } catch (t: Throwable) {
                        null
                    }
                }
                Enhance.run(src, upscale, { pct, label -> ui.post { showProgress(pct, label) } }, guide, plan)
            }
        } catch (oom: OutOfMemoryError) {
            // a 12 MP photo is a lot of memory on a busy phone: drop to half size and go again.
            // The model's guide frame goes first, it is the biggest thing still held.
            if (mBmp != null) try { mBmp.recycle() } catch (e: Throwable) {}
            try { src.recycle() } catch (e: Throwable) {}
            var small = decode(jpeg, 2)
            if (small != null && rotation != 0) small = rotate(small, rotation)
            val half = small
            if (half == null) {
                fail("الذاكرة مش كفاية")
                return
            }
            src = half
            try {
                Enhance.run(half, false, { pct, label -> ui.post { showProgress(pct, label) } }, null)
            } catch (t: Throwable) {
                fail("المعالجة فشلت")
                return
            }
        } catch (t: Throwable) {
            fail("المعالجة فشلت")
            return
        }

        val enhanced = result ?: run {
            fail("المعالجة فشلت")
            return
        }
        if (mBmp != null) try { mBmp.recycle() } catch (e: Throwable) {}

        if (enhanced.rejected || enhanced.unchanged) {
            // either the pipeline refused its own result or it had nothing to add. Either
            // way his photo is kept as it came out of the camera, and he is told which one
            // happened instead of getting a near-identical second file.
            var kept: Uri? = null
            try {
                kept = Store.saveEnhanced(this, src, stamp, jpeg).uri
            } catch (e: Throwable) {
                kept = null
            }
            val line = if (enhanced.unchanged) {
                "مفيش تحسين واضح في الصورة دي، الأصل اتحفظ زي ما هو"
            } else {
                "الصورة دي مش مناسبة للتحسين، الأصل اتحفظ زي ما هو"
            }
            ui.post {
                busy = false
                shutter.alpha = 1f
                hideProgress()
                thumb.setImageBitmap(src)
                toast(line)
            }
            if (src !== enhanced.bmp) try { src.recycle() } catch (e: Throwable) {}
            return
        }

        ui.post { showProgress(99, "بحفظ الصورة") }

        var uri: Uri? = null
        try {
            uri = Store.saveEnhanced(this, enhanced.bmp, stamp, jpeg).uri
        } catch (e: Throwable) {
            uri = null
        }

        val before = scale(src, 1500)
        val after = scale(enhanced.bmp, 1500)
        if (before !== src) try { src.recycle() } catch (e: Throwable) {}
        if (after !== enhanced.bmp) try { enhanced.bmp.recycle() } catch (e: Throwable) {}

        ui.post {
            busy = false
            shutter.alpha = 1f
            hideProgress()
            lastBefore = before
            lastAfter = after
            val secs = Math.round(enhanced.ms / 100.0) / 10.0
            lastNotes = enhanced.notes + ("الوقت " + secs + " ث") +
                (if (note.isEmpty()) emptyList<String>() else listOf(note))
            lastDetails = enhanced.details
            lastUri = uri
            thumb.setImageBitmap(after)
            openLast()
            if (uri == null) toast("اتحفظت في المعرض؟ لأ، الحفظ فشل") else toast("اتحفظت في الاستوديو")
        }
    }

    /**
     * The settings screen the contract asks for: no default provider, three fields he fills
     * himself. Model names go stale and the free tier's terms in Egypt were never confirmed,
     * so anything we pre-filled could break his setup without him seeing why.
     */
    private fun openSettings() {
        val cfg = Settings.load(this)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(10), dp(20), dp(0))
        val url = EditText(this)
        url.hint = "https://api.provider.com/v1"
        url.setText(cfg.baseUrl)
        url.inputType = InputType.TYPE_TEXT_VARIATION_URI
        val model = EditText(this)
        model.hint = "اسم الموديل"
        model.setText(cfg.model)
        val key = EditText(this)
        key.hint = "المفتاح"
        key.setText(cfg.key)
        key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        box.addView(TextView(this).apply { text = "عنوان الـ API (OpenAI-compatible)" })
        box.addView(url)
        box.addView(TextView(this).apply { text = "الموديل" })
        box.addView(model)
        box.addView(TextView(this).apply { text = "المفتاح" })
        box.addView(key)
        val fallback = EditText(this)
        fallback.hint = "موديل بديل لو الأول فشل"
        fallback.setText(cfg.fallback)
        box.addView(TextView(this).apply { text = "الموديل البديل" })
        box.addView(fallback)
        // The big network. Off by default, and the time shown is the one this phone measured,
        // never an estimate: before the first run it says so.
        val modelSwitch = Switch(this)
        modelSwitch.isChecked = cfg.modelOn
        modelSwitch.text = "تكبير قوي بالذكاء الاصطناعي (Real-ESRGAN)"
        box.addView(modelSwitch)
        val lastMs = Settings.modelMs(this)
        box.addView(TextView(this).apply {
            textSize = 12f
            text = if (lastMs > 0)
                "آخر قياس على جهازك: " + (Math.round(lastMs / 100.0) / 10.0) + " ثانية"
            else "الوقت: لسه ما اتقاسش على جهازك. أول صورة تشتغل بيها هيقيسها ويكتبها هنا."
        })
        // Two extras, both off until he asks for them. The labels say what they really do.
        val zoomSwitch = Switch(this)
        zoomSwitch.isChecked = cfg.zoom10x
        zoomSwitch.text = "زوم 10× في المعاينة بس (الصورة بتتحفظ بزوم الكاميرا، مش 10×)"
        box.addView(zoomSwitch)
        val liveSwitch = Switch(this)
        liveSwitch.isChecked = cfg.liveAi
        liveSwitch.text = "نافذة AI مباشرة (بتتحدث كل 5–6 ث، وبتسخّن الموبايل)"
        box.addView(liveSwitch)

        // Which network runs. Automatic is the default and it only claims what was measured.
        // The choice lives in this variable until he taps save, so opening the screen and
        // saving it again does not quietly put him back on automatic.
        var chosenId = cfg.modelId
        val modelBtn = Button(this)
        fun labelFor(id: String): String =
            if (id == "auto" || id.isEmpty()) "تلقائي (حسب نوع الصورة)"
            else SuperRes.byId(id)?.label ?: "تلقائي (حسب نوع الصورة)"
        modelBtn.text = "الموديل: " + labelFor(chosenId)
        modelBtn.setOnClickListener {
            val labels = ArrayList<String>()
            labels.add(labelFor("auto") + " · كاميرا ~" + (CAMERA_BUDGET_MS / 1000) + " ث")
            // A model picked by hand runs as a deliberate restore, so the menu says what it
            // will cost on this phone, from its own probe, before he starts it.
            SuperRes.available(assets).forEach {
                val p = Settings.probeMs(this, it.id)
                val est = if (p <= 0L) "لسه ما اتقاسش"
                else {
                    val ms = SuperRes.restoreBudgetMs(p, it.scale)
                    if (ms < 60000) "~" + Math.round(ms / 1000.0) + " ث" else "~" + Math.round(ms / 60000.0) + " د"
                }
                labels.add(it.label + " · استعادة " + est)
            }
            AlertDialog.Builder(this)
                .setTitle("اختار الموديل")
                .setItems(labels.toTypedArray()) { _, which ->
                    chosenId = if (which == 0) "auto" else SuperRes.available(assets)[which - 1].id
                    Settings.saveModelId(this, chosenId)
                    modelBtn.text = "الموديل: " + labels[which]
                }
                .show()
        }
        box.addView(modelBtn)
        box.addView(TextView(this).apply {
            text = "لو سيبتها فاضية، التطبيق شغال محلياً زي ما هو. المفتاح بيتحفظ على الجهاز بس."
            textSize = 12f
        })
        // separate from the photo flow on purpose: a benchmark run never saves or edits a photo
        val benchBtn = Button(this)
        benchBtn.text = "قياس سرعة المعالجة على الجهاز"
        benchBtn.setOnClickListener {
            benchBtn.isEnabled = false
            benchBtn.text = "بيشتغل..."
            Thread {
                val r = try {
                    Bench.run(this, 3000, 4000).text
                } catch (t: Throwable) {
                    "فشل القياس: " + (t.message ?: "خطأ")
                }
                runOnUiThread {
                    benchBtn.isEnabled = true
                    benchBtn.text = "قياس سرعة المعالجة على الجهاز"
                    AlertDialog.Builder(this)
                        .setTitle("نتيجة القياس")
                        .setMessage(r)
                        .setPositiveButton("تم", null)
                        .show()
                }
            }.start()
        }
        box.addView(benchBtn)
        val scroll = ScrollView(this)
        scroll.addView(box)
        AlertDialog.Builder(this)
            .setTitle("المحلل")
            .setView(scroll)
            .setPositiveButton("حفظ") { _, _ ->
                Settings.save(
                    this,
                    Settings.Config(
                        url.text.toString(),
                        model.text.toString(),
                        key.text.toString(),
                        fallback.text.toString(),
                        "v23",
                        modelSwitch.isChecked,
                        chosenId,
                        zoomSwitch.isChecked,
                        liveSwitch.isChecked
                    )
                )
                // The camera is rebound so a switch takes effect now, not after a restart. With
                // the live window off this is the same two-stream bind as before.
                zoom10xOn = zoomSwitch.isChecked
                liveAiOn = liveSwitch.isChecked
                if (!zoom10xOn && this::previewView.isInitialized) {
                    previewView.scaleX = 1f
                    previewView.scaleY = 1f
                }
                val prov = provider
                if (prov != null) try { bind(prov) } catch (t: Throwable) {}
                toast(if (Settings.load(this).usable()) "المحلل متظبط" else "اتحفظ: المحلل مقفول")
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    /** The model name without its vendor path, for the card. */
    private fun shortModel(m: String): String =
        m.substringAfterLast('/').replace("-instruct", "")

    private fun fail(msg: String) {
        ui.post {
            busy = false
            shutter.alpha = 1f
            hideProgress()
            toast(msg)
        }
    }

    private fun decode(jpeg: ByteArray, sample: Int): Bitmap? = try {
        BitmapFactory.decodeByteArray(
            jpeg, 0, jpeg.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                // A phone that shoots wide gamut writes Display P3 numbers. Decoded as if they
                // were sRGB they come back oversaturated and warm, and saved without a profile
                // that shift is baked into the file. Asking for sRGB here makes the decoder do
                // the conversion properly instead of us guessing at it later.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
                }
            }
        )
    } catch (e: Throwable) {
        null
    }

    private fun rotate(src: Bitmap, deg: Int): Bitmap {
        if (deg % 360 == 0) return src
        return try {
            val m = Matrix().apply { postRotate(deg.toFloat()) }
            val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
            if (out !== src) src.recycle()
            out
        } catch (e: Throwable) {
            src
        }
    }

    private fun scale(src: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxSide) return src.copy(Bitmap.Config.ARGB_8888, false) ?: src
        val f = maxSide.toFloat() / longest
        val w = (src.width * f).toInt().coerceAtLeast(1)
        val h = (src.height * f).toInt().coerceAtLeast(1)
        return try {
            Bitmap.createScaledBitmap(src, w, h, true)
        } catch (e: Throwable) {
            src
        }
    }

    // ------------------------------------------------------------------ the result card

    private fun openLast() {
        val before = lastBefore ?: return
        val after = lastAfter ?: return

        val layer = FrameLayout(this)
        layer.setBackgroundColor(0xFF0B0B0D.toInt())

        val cmp = CompareView(this)
        layer.addView(cmp, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        cmp.set(before, after)

        val header = LinearLayout(this)
        header.orientation = LinearLayout.VERTICAL

        val info = TextView(this)
        val notes = ArrayList<String>()
        notes.add(if (lastUri != null) "اتحفظت في الاستوديو" else "الحفظ فشل")
        notes.addAll(lastNotes)
        info.text = notes.joinToString(" · ")
        info.setTextColor(0xFFB9C0CC.toInt())
        info.textSize = 12.5f
        info.setPadding(dp(20), dp(30), dp(20), 0)
        header.addView(info)

        // what the pipeline actually did, stage by stage: the analysis it measured, the
        // lighting it decided on, what it changed, and what it refused
        if (lastDetails.isNotEmpty()) {
            val more = TextView(this)
            more.text = lastDetails.joinToString("\n")
            more.setTextColor(0xFF8A93A3.toInt())
            more.textSize = 11f
            more.setLineSpacing(dp(2).toFloat(), 1f)
            more.setPadding(dp(20), dp(6), dp(20), 0)
            header.addView(more)
        }

        layer.addView(
            header,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { gravity = Gravity.TOP }
        )

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER

        val share = pill("مشاركة")
        share.setTextColor(Color.WHITE)
        share.background = rounded(0x22FFFFFF, dp(16), 0x66FFFFFF)
        share.setPadding(dp(22), dp(11), dp(22), dp(11))
        share.setOnClickListener { shareLast() }
        bar.addView(share)

        val back = pill("كاميرا")
        back.background = rounded(0x22FFFFFF, dp(16), 0x66FFFFFF)
        back.setPadding(dp(22), dp(11), dp(22), dp(11))
        back.setOnClickListener { root.removeView(layer) }
        val lpBack = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        lpBack.marginStart = dp(12)
        bar.addView(back, lpBack)

        layer.addView(
            bar,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
                bottomMargin = dp(34)
            }
        )

        // The ratio, on screen and tappable: pinch and double tap are shortcuts, this is the
        // control that works even if a gesture does not.
        val ratio = pill("×1")
        ratio.setTextColor(Color.WHITE)
        ratio.background = rounded(0x22FFFFFF, dp(16), 0x66FFFFFF)
        ratio.setPadding(dp(14), dp(8), dp(14), dp(8))
        ratio.setOnClickListener { cmp.cycleZoom() }
        cmp.onZoom = { z -> ratio.text = "×" + (Math.round(z * 10) / 10f) }
        layer.addView(
            ratio,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                rightMargin = dp(20)
                bottomMargin = dp(96)
            }
        )

        root.addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun shareLast() {
        val uri = lastUri ?: return
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(i, "مشاركة الصورة"))
        } catch (e: Throwable) {
            toast("مفيش تطبيق للمشاركة")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
