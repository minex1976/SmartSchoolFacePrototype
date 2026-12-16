package com.smartschool.faceprototype

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.YuvImage
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.acos
import kotlin.math.abs

class MainActivity : AppCompatActivity() {
    private enum class Mode { IDLE, ENROLL, RECOGNIZE }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: FaceOverlay
    private lateinit var statusText: TextView
    private lateinit var detailText: TextView
    private lateinit var recordsText: TextView
    private lateinit var idInput: EditText
    private lateinit var nameInput: EditText
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var store: FaceTemplateStore
    private var embedder: FaceEmbedder? = null
    private var detector: FaceDetector? = null
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var mode = Mode.IDLE
    @Volatile private var currentIdentityId = ""
    @Volatile private var currentDisplayName = ""
    private val frameBusy = AtomicBoolean(false)
    private var stableFrames = 0
    private var lastCenterX = -1f
    private var lastCenterY = -1f
    private var lastEmbeddingAt = 0L
    private val enrollmentSamples = mutableListOf<FloatArray>()
    private var lastUiUpdate = 0L

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else showStatus("Camera permission required", "Allow camera access to enroll or recognize a test identity.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        store = FaceTemplateStore(this)
        try {
            embedder = FaceEmbedder(this)
        } catch (e: Exception) {
            showStatus("Recognition model unavailable", e.message ?: "The MobileFaceNet model could not be loaded.")
        }
        buildScreen()
        refreshRecords()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 24, 39))
            setPadding(dp(12), dp(12), dp(12), dp(10))
        }
        val heading = text("SmartSchool Face Enrollment & Recognition", 19f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        val explanation = text("On-device test · encrypted templates · no face photos saved", 11f, 0xFFB8C4D6.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(heading)
        root.addView(explanation)

        val cameraFrame = FrameLayout(this).apply { setBackgroundColor(0xFF202B3B.toInt()) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        overlay = FaceOverlay(this)
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(8) })

        statusText = text("Starting camera…", 17f, 0xFFFFC36B.toInt(), true).apply { gravity = Gravity.CENTER }
        detailText = text("Loading recognition model and camera", 11f, 0xFFD2D9E4.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(3), dp(4), dp(6))
        }
        root.addView(statusText)
        root.addView(detailText)

        idInput = EditText(this).apply {
            hint = "Test identity ID (e.g. TEST-001)"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF9AA8BA.toInt())
            setPadding(dp(10), 0, dp(10), 0)
            setBackgroundColor(0xFF263449.toInt())
        }
        nameInput = EditText(this).apply {
            hint = "Display name (test identity only)"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF9AA8BA.toInt())
            setPadding(dp(10), 0, dp(10), 0)
            setBackgroundColor(0xFF263449.toInt())
        }
        root.addView(idInput, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(5) })
        root.addView(nameInput, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(7) })

        val enrollButton = button("Enroll test identity") { beginEnrollment() }
        val recognizeButton = button("Recognize saved identity") { beginRecognition() }
        val stopButton = button("Stop scanning") { mode = Mode.IDLE; showStatus("Scanning stopped", "Camera preview remains active. Choose enrollment or recognition to continue.") }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        actions.addView(enrollButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(4) })
        actions.addView(recognizeButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(4) })
        root.addView(actions)
        root.addView(stopButton, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })

        val recordsHeading = text("Saved encrypted templates", 14f, Color.WHITE, true).apply {
            setPadding(0, dp(8), 0, dp(2))
        }
        recordsText = text("Checking local storage…", 11f, 0xFFD2D9E4.toInt())
        val recordsScroll = ScrollView(this).apply {
            addView(recordsText)
            isFillViewport = true
        }
        root.addView(recordsHeading)
        root.addView(recordsScroll, LinearLayout.LayoutParams(-1, dp(82)))
        val clearButton = button("Delete all test templates") {
            AlertDialog.Builder(this)
                .setTitle("Delete all saved test templates?")
                .setMessage("This permanently deletes the encrypted face embeddings stored by this prototype on this device.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    try {
                        store.deleteAll()
                        refreshRecords()
                        showStatus("All test templates deleted", "The encrypted local template file has been removed.")
                    } catch (e: Exception) { showStatus("Deletion failed", e.message ?: "Storage error") }
                }.show()
        }
        root.addView(clearButton, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(4) })
        setContentView(root)
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun beginEnrollment() {
        val id = idInput.text.toString().trim()
        val name = nameInput.text.toString().trim()
        if (id.isBlank() || name.isBlank()) {
            showStatus("Enter test identity details", "Provide a test ID and display name before enrollment.")
            return
        }
        if (embedder == null) {
            showStatus("Recognition model unavailable", "The build did not include mobilefacenet.tflite. Check the GitHub Actions model-download step.")
            return
        }
        enrollmentSamples.clear()
        currentIdentityId = id
        currentDisplayName = name
        stableFrames = 0
        lastCenterX = -1f
        mode = Mode.ENROLL
        showStatus("Enrollment started", "Keep one face centered and steady. Three valid live embeddings will be generated and saved automatically.")
    }

    private fun beginRecognition() {
        val templates = try { store.all() } catch (e: Exception) {
            showStatus("Could not read saved templates", e.message ?: "Encrypted storage error")
            return
        }
        if (templates.isEmpty()) {
            showStatus("No saved identities", "Enroll a test identity first. Saved templates remain on this device.")
            return
        }
        if (embedder == null) {
            showStatus("Recognition model unavailable", "The MobileFaceNet model is not loaded.")
            return
        }
        stableFrames = 0
        lastCenterX = -1f
        mode = Mode.RECOGNIZE
        showStatus("Recognition started", "Look at the camera. The app will compare live embeddings with encrypted saved templates.")
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val options = FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                    .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                    .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
                    .enableTracking()
                    .setMinFaceSize(0.10f)
                    .build()
                detector = FaceDetection.getClient(options)
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { proxy ->
                    if (!frameBusy.compareAndSet(false, true)) { proxy.close(); return@setAnalyzer }
                    val bitmap = try { imageProxyToUprightBitmap(proxy) } catch (e: Exception) {
                        proxy.close()
                        frameBusy.set(false)
                        runOnUiThread { showStatus("Camera frame conversion failed", e.message ?: "Could not decode camera frame") }
                        return@setAnalyzer
                    }
                    proxy.close()
                    val input = InputImage.fromBitmap(bitmap, 0)
                    detector?.process(input)
                        ?.addOnSuccessListener(ContextCompat.getMainExecutor(this)) { faces ->
                            processDetectedFrame(bitmap, faces)
                        }
                        ?.addOnFailureListener(ContextCompat.getMainExecutor(this)) { error ->
                            bitmap.recycle()
                            frameBusy.set(false)
                            showStatus("Face analysis failed", error.localizedMessage ?: "ML Kit error")
                        }
                        ?: run { bitmap.recycle(); frameBusy.set(false) }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                showStatus("Camera ready", "Choose Enroll test identity or Recognize saved identity. Face detection alone does not count as enrollment.")
            } catch (e: Exception) {
                showStatus("Unable to start camera", e.localizedMessage ?: "Camera initialization failed")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processDetectedFrame(bitmap: Bitmap, faces: List<Face>) {
        val now = System.currentTimeMillis()
        if (now - lastUiUpdate > 150) {
            lastUiUpdate = now
            overlay.update(faces.map { RectF(it.boundingBox) }, bitmap.width, bitmap.height, faces.size == 1)
        }
        if (faces.size != 1) {
            stableFrames = 0
            lastCenterX = -1f
            if (mode != Mode.IDLE) showStatus(if (faces.isEmpty()) "No face detected" else "Multiple faces detected", "Enrollment and recognition require exactly one visible face.")
            bitmap.recycle()
            frameBusy.set(false)
            return
        }
        val face = faces[0]
        val box = face.boundingBox
        val centerX = box.exactCenterX() / bitmap.width
        val centerY = box.exactCenterY() / bitmap.height
        val sizeOk = box.width() >= bitmap.width * 0.18f && box.height() >= bitmap.height * 0.18f
        val poseOk = abs(face.headEulerAngleY) < 18f && abs(face.headEulerAngleZ) < 15f
        val landmarksOk = face.getLandmark(FaceLandmark.LEFT_EYE) != null &&
            face.getLandmark(FaceLandmark.RIGHT_EYE) != null &&
            face.getLandmark(FaceLandmark.MOUTH_LEFT) != null &&
            face.getLandmark(FaceLandmark.MOUTH_RIGHT) != null &&
            (face.getContour(FaceContour.NOSE_BRIDGE)?.points?.isNotEmpty() == true || face.getLandmark(FaceLandmark.NOSE_BASE) != null)
        val centered = centerX in 0.25f..0.75f && centerY in 0.20f..0.80f
        val stable = lastCenterX >= 0f && abs(centerX - lastCenterX) < 0.025f && abs(centerY - lastCenterY) < 0.025f
        stableFrames = if (stable) (stableFrames + 1).coerceAtMost(30) else 1
        lastCenterX = centerX
        lastCenterY = centerY
        val ready = sizeOk && poseOk && landmarksOk && centered
        if (!ready) {
            val reasons = buildList {
                if (!sizeOk) add("move closer")
                if (!poseOk) add("look straight")
                if (!landmarksOk) add("keep eyes, nose and mouth visible")
                if (!centered) add("center your face")
            }
            if (mode != Mode.IDLE) showStatus("Face detected — adjust position", reasons.joinToString(" · "))
            bitmap.recycle()
            frameBusy.set(false)
            return
        }
        if (mode == Mode.IDLE) {
            showStatus("Face detected — quality checks passed", "Ready. Choose enrollment to save an encrypted template, or recognition to compare against saved templates.")
            bitmap.recycle()
            frameBusy.set(false)
            return
        }
        if (stableFrames < 8 || now - lastEmbeddingAt < 650) {
            showStatus(if (mode == Mode.ENROLL) "Preparing enrollment" else "Preparing recognition", "Face quality passed · stability $stableFrames/8")
            bitmap.recycle()
            frameBusy.set(false)
            return
        }
        lastEmbeddingAt = now
        val activeMode = mode
        val identityId = currentIdentityId
        val displayName = currentDisplayName
        cameraExecutor.execute {
            try {
                val vector = embedder?.embedding(bitmap, face) ?: throw IllegalStateException("Recognition model is not loaded")
                if (activeMode == Mode.ENROLL && mode == Mode.ENROLL) {
                    enrollmentSamples.add(vector)
                    val count = enrollmentSamples.size
                    runOnUiThread { showStatus("Embedding generated $count/3", "${vector.size}-dimensional finite, L2-normalized embedding. No face photo is being saved.") }
                    if (count >= 3) {
                        val averaged = averageAndNormalize(enrollmentSamples)
                        store.save(identityId, displayName, averaged)
                        enrollmentSamples.clear()
                        mode = Mode.IDLE
                        runOnUiThread {
                            refreshRecords()
                            showStatus("ENROLLMENT SAVED", "Identity $identityId was encrypted and committed to local storage. Restart the app, then use Recognize saved identity to verify retrieval.")
                        }
                    }
                } else if (activeMode == Mode.RECOGNIZE && mode == Mode.RECOGNIZE) {
                    val templates = store.all()
                    val best = templates.mapNotNull { template ->
                        if (template.embedding.size != vector.size || template.modelVersion != FaceTemplateStore.MODEL_VERSION) null
                        else template to angularDistanceDegrees(vector, template.embedding)
                    }.minByOrNull { it.second }
                    if (best == null) {
                        runOnUiThread { showStatus("No compatible saved templates", "Saved template dimensions do not match this model. Re-enroll using this model version.") }
                    } else {
                        val (template, angle) = best
                        // Qualcomm's published MobileFaceNet demo uses 74.18 degrees as its default angle threshold.
                        val matched = angle < 74.18f
                        runOnUiThread {
                            showStatus(
                                if (matched) "MATCH CANDIDATE: ${template.displayName}" else "UNKNOWN FACE",
                                "ID: ${template.id} · angle: ${"%.2f".format(angle)}° · model demo threshold: 74.18°\nThis is a prototype threshold; calibrate and validate before any attendance use."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { showStatus("Recognition pipeline error", e.message ?: e.javaClass.simpleName) }
            } finally {
                bitmap.recycle()
                frameBusy.set(false)
            }
        }
    }

    private fun averageAndNormalize(samples: List<FloatArray>): FloatArray {
        require(samples.isNotEmpty())
        val size = samples.first().size
        require(samples.all { it.size == size })
        val average = FloatArray(size) { i -> samples.map { it[i] }.average().toFloat() }
        val norm = kotlin.math.sqrt(average.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        require(norm.isFinite() && norm > 1e-8f && average.all { it.isFinite() })
        return FloatArray(size) { average[it] / norm }
    }

    private fun angularDistanceDegrees(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size)
        var dot = 0.0
        for (i in a.indices) dot += a[i].toDouble() * b[i].toDouble()
        return Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0))).toFloat()
    }

    /** Converts CameraX YUV_420_888 to an upright bitmap; no mirrored preview transform is applied. */
    private fun imageProxyToUprightBitmap(proxy: androidx.camera.core.ImageProxy): Bitmap {
        val width = proxy.width
        val height = proxy.height
        val yPlane = proxy.planes[0]
        val uPlane = proxy.planes[1]
        val vPlane = proxy.planes[2]
        val nv21 = ByteArray(width * height + width * height / 2)
        var output = 0
        val yBuffer = yPlane.buffer.duplicate()
        for (row in 0 until height) {
            val rowStart = row * yPlane.rowStride
            for (col in 0 until width) nv21[output++] = yBuffer.get(rowStart + col * yPlane.pixelStride)
        }
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()
        for (row in 0 until chromaHeight) {
            for (col in 0 until chromaWidth) {
                val uIndex = row * uPlane.rowStride + col * uPlane.pixelStride
                val vIndex = row * vPlane.rowStride + col * vPlane.pixelStride
                nv21[output++] = vBuffer.get(vIndex)
                nv21[output++] = uBuffer.get(uIndex)
            }
        }
        val jpeg = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, width, height, null)
            .compressToJpeg(Rect(0, 0, width, height), 88, jpeg)
        val decoded = BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size())
            ?: throw IllegalStateException("Could not decode camera frame")
        val rotation = proxy.imageInfo.rotationDegrees
        if (rotation == 0) return decoded
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        decoded.recycle()
        return rotated
    }

    private fun refreshRecords() {
        try {
            val templates = store.all()
            recordsText.text = if (templates.isEmpty()) {
                "No templates saved yet. Enroll a test identity to verify encrypted storage."
            } else templates.joinToString("\n") { item ->
                "${item.id} · ${item.displayName}\n${item.embedding.size}-D embedding · ${item.modelVersion}\n${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.createdAt))} · encrypted"
            }
        } catch (e: Exception) {
            recordsText.text = "Storage verification failed: ${e.message}"
        }
    }

    private fun showStatus(title: String, details: String) {
        if (!::statusText.isInitialized) return
        statusText.text = title
        detailText.text = details
        statusText.setTextColor(when {
            title.contains("SAVED") || title.contains("MATCH CANDIDATE") -> 0xFF36C7A5.toInt()
            title.contains("error", true) || title.contains("failed", true) -> 0xFFFF7777.toInt()
            else -> 0xFFFFC36B.toInt()
        })
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        mode = Mode.IDLE
        cameraProvider?.unbindAll()
        detector?.close()
        embedder?.close()
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}

private class FaceOverlay(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private var rects: List<RectF> = emptyList()
    private var sourceWidth = 1
    private var sourceHeight = 1
    private var acceptable = false

    fun update(newRects: List<RectF>, width: Int, height: Int, good: Boolean) {
        rects = newRects
        sourceWidth = width.coerceAtLeast(1)
        sourceHeight = height.coerceAtLeast(1)
        acceptable = good
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = kotlin.math.max(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
        val dx = (width - sourceWidth * scale) / 2f
        val dy = (height - sourceHeight * scale) / 2f
        paint.color = if (acceptable) 0xFF36C7A5.toInt() else 0xFFFFC36B.toInt()
        rects.forEach { r ->
            val mapped = RectF(r.left * scale + dx, r.top * scale + dy, r.right * scale + dx, r.bottom * scale + dy)
            canvas.drawRoundRect(mapped, 18f, 18f, paint)
        }
    }
}
