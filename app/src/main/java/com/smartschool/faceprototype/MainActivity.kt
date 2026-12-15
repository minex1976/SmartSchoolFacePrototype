package com.smartschool.faceprototype

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: FaceOverlay
    private lateinit var statusText: TextView
    private lateinit var detailText: TextView
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var lastUiUpdate = 0L

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else showStatus("Camera permission is required", "Allow camera access to start live face scanning.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildScreen()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101827.toInt())
            setPadding(dp(16), dp(18), dp(16), dp(14))
        }
        val heading = TextView(this).apply {
            text = "SmartSchool Face Prototype"
            textSize = 21f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        val subheading = TextView(this).apply {
            text = "Live scanning · No capture button · No images or face templates are saved"
            textSize = 12f
            setTextColor(0xFFB8C4D6.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14))
        }
        val cameraFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF202B3B.toInt())
            clipToOutline = true
        }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        overlay = FaceOverlay(this)
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(heading)
        root.addView(subheading)
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        statusText = TextView(this).apply {
            textSize = 18f
            setTextColor(0xFF36C7A5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(5))
            text = "Starting camera…"
        }
        detailText = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFD2D9E4.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), dp(8))
            text = "Waiting for camera frames"
        }
        root.addView(statusText)
        root.addView(detailText)
        setContentView(root)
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
                    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                    .enableTracking()
                    .setMinFaceSize(0.08f)
                    .build()
                val detector = FaceDetection.getClient(options)
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { proxy ->
                    val mediaImage = proxy.image
                    if (mediaImage == null) { proxy.close(); return@setAnalyzer }
                    val image = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
                    detector.process(image)
                        .addOnSuccessListener { faces ->
                            val assessment = assess(faces, image.width, image.height)
                            runOnUiThread {
                                overlay.update(assessment.faceRects, image.width, image.height, assessment.acceptable)
                                val now = System.currentTimeMillis()
                                if (now - lastUiUpdate > 120) {
                                    lastUiUpdate = now
                                    statusText.text = assessment.title
                                    statusText.setTextColor(if (assessment.acceptable) 0xFF36C7A5.toInt() else 0xFFFFC36B.toInt())
                                    detailText.text = assessment.details
                                }
                            }
                        }
                        .addOnFailureListener { error ->
                            runOnUiThread { showStatus("Face detector error", error.localizedMessage ?: "Unknown ML Kit error") }
                        }
                        .addOnCompleteListener { proxy.close() }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                showStatus("Scanning continuously", "Move into the frame. The app analyzes live frames automatically.")
            } catch (e: Exception) {
                showStatus("Unable to start camera", e.localizedMessage ?: "Camera initialization failed")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private data class Assessment(val title: String, val details: String, val acceptable: Boolean, val faceRects: List<RectF>)

    private fun assess(faces: List<Face>, imageWidth: Int, imageHeight: Int): Assessment {
        val rects = faces.map { RectF(it.boundingBox) }
        if (faces.isEmpty()) return Assessment("No face detected", "Look toward the camera and make sure your face is visible.", false, rects)
        if (faces.size > 1) return Assessment("Multiple faces detected", "Only one person should be visible during enrollment or identity checking.", false, rects)
        val face = faces[0]
        val b = face.boundingBox
        val widthRatio = b.width().toFloat() / imageWidth
        val heightRatio = b.height().toFloat() / imageHeight
        val cx = b.centerX().toFloat() / imageWidth
        val cy = b.centerY().toFloat() / imageHeight
        val centered = cx in 0.30f..0.70f && cy in 0.22f..0.78f
        val sizeOk = widthRatio >= 0.18f && heightRatio >= 0.18f
        val leftEye = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.LEFT_EYE)
        val rightEye = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.RIGHT_EYE)
        val nose = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.NOSE_BASE)
        val mouthLeft = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.MOUTH_LEFT)
        val mouthRight = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.MOUTH_RIGHT)
        val landmarksOk = leftEye != null && rightEye != null && nose != null
        val poseOk = abs(face.headEulerAngleY) < 20f && abs(face.headEulerAngleZ) < 18f
        val missing = buildList {
            if (!centered) add("Center your face")
            if (!sizeOk) add("Move a little closer")
            if (!landmarksOk) add("Keep both eyes and nose visible")
            if (!poseOk) add("Look straight at the camera")
        }
        val ready = missing.isEmpty()
        val landmarks = if (landmarksOk) "5-point landmarks: ${if (mouthLeft != null && mouthRight != null) "available" else "3/5 available"}" else "Required landmarks not found"
        val title = if (ready) "Face detected — quality checks passed" else "Face detected — adjust position"
        val details = "Track ID: ${face.trackingId ?: "not assigned"} · Face: ${(widthRatio * 100).toInt()}% width · Yaw ${face.headEulerAngleY.toInt()}° · Roll ${face.headEulerAngleZ.toInt()}°\n$landmarks${if (missing.isNotEmpty()) "\n${missing.joinToString(" · ")}" else "\nLive detection is ready; recognition is not yet enabled in this prototype."}"
        return Assessment(title, details, ready, rects)
    }

    private fun showStatus(title: String, details: String) {
        statusText.text = title
        detailText.text = details
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}

private class FaceOverlay(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private var rects: List<RectF> = emptyList()
    private var sourceWidth = 1
    private var sourceHeight = 1
    private var good = false

    fun update(newRects: List<RectF>, width: Int, height: Int, acceptable: Boolean) {
        rects = newRects
        sourceWidth = width.coerceAtLeast(1)
        sourceHeight = height.coerceAtLeast(1)
        good = acceptable
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // PreviewView uses FILL_CENTER. This overlay is intentionally diagnostic; coordinates
        // are scaled to the view. Final production overlay should use CameraX output transforms.
        val scale = max(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
        val dx = (width - sourceWidth * scale) / 2f
        val dy = (height - sourceHeight * scale) / 2f
        paint.color = if (good) 0xFF36C7A5.toInt() else 0xFFFFC36B.toInt()
        rects.forEach { r ->
            val mapped = RectF(r.left * scale + dx, r.top * scale + dy, r.right * scale + dx, r.bottom * scale + dy)
            canvas.drawRoundRect(mapped, 18f, 18f, paint)
        }
    }
}
