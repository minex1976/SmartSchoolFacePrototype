package com.smartschool.faceprototype

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.sqrt

/** MobileFaceNet 112x112 RGB -> 128-D embedding. */
class FaceEmbedder(context: Context) : AutoCloseable {
    private val interpreter: Interpreter
    private val inputSize = 112
    private val outputSize: Int
    private val inputIsNhwc: Boolean

    init {
        val mapped = context.assets.openFd("mobilefacenet.tflite").use { modelFile ->
            FileInputStream(modelFile.fileDescriptor).channel.use { channel ->
                channel.map(FileChannel.MapMode.READ_ONLY, modelFile.startOffset, modelFile.declaredLength)
            }
        }
        interpreter = Interpreter(mapped, Interpreter.Options().setNumThreads(4))
        val inputTensor = interpreter.getInputTensor(0)
        val inputShape = inputTensor.shape()
        require(inputTensor.dataType() == DataType.FLOAT32) { "Model input must be FLOAT32, found ${inputTensor.dataType()}" }
        inputIsNhwc = when {
            inputShape.contentEquals(intArrayOf(1, 112, 112, 3)) -> true
            inputShape.contentEquals(intArrayOf(1, 3, 112, 112)) -> false
            else -> throw IllegalArgumentException("Unexpected model input shape: ${inputShape.contentToString()}")
        }
        val outputTensor = interpreter.getOutputTensor(0)
        require(outputTensor.dataType() == DataType.FLOAT32) { "Model output must be FLOAT32, found ${outputTensor.dataType()}" }
        val outputShape = outputTensor.shape()
        require(outputShape.size == 2 && outputShape[0] == 1) { "Unexpected model output shape: ${outputShape.contentToString()}" }
        outputSize = outputShape[1]
        require(outputSize > 0) { "Model output tensor has no embedding dimensions" }
    }

    fun embedding(bitmap: Bitmap, face: Face): FloatArray {
        val aligned = alignFivePoints(bitmap, face)
        try {
            val input = ByteBuffer.allocateDirect(1 * inputSize * inputSize * 3 * 4)
                .order(ByteOrder.nativeOrder())
            val pixels = IntArray(inputSize * inputSize)
            aligned.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
            // Qualcomm AI Hub model image inputs use RGB values in [0,1].
            if (inputIsNhwc) {
                for (pixel in pixels) {
                    input.putFloat(((pixel shr 16) and 0xff) / 255f)
                    input.putFloat(((pixel shr 8) and 0xff) / 255f)
                    input.putFloat((pixel and 0xff) / 255f)
                }
            } else {
                for (shift in intArrayOf(16, 8, 0)) {
                    for (pixel in pixels) input.putFloat(((pixel shr shift) and 0xff) / 255f)
                }
            }
            input.rewind()
            val output = Array(1) { FloatArray(outputSize) }
            interpreter.run(input, output)
            val vector = output[0]
            require(vector.all { it.isFinite() }) { "Model returned non-finite embedding values" }
            val norm = sqrt(vector.sumOf { it.toDouble() * it.toDouble() }).toFloat()
            require(norm.isFinite() && norm > 1e-8f) { "Model returned a zero or invalid embedding" }
            return FloatArray(vector.size) { vector[it] / norm }
        } finally {
            aligned.recycle()
        }
    }

    /** Least-squares 5-point affine alignment to the standard 112x112 ArcFace template. */
    private fun alignFivePoints(bitmap: Bitmap, face: Face): Bitmap {
        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
            ?: throw IllegalArgumentException("Left eye landmark missing")
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
            ?: throw IllegalArgumentException("Right eye landmark missing")
        val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
            ?: throw IllegalArgumentException("Left mouth landmark missing")
        val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
            ?: throw IllegalArgumentException("Right mouth landmark missing")
        val nose = face.getContour(FaceContour.NOSE_BRIDGE)?.points?.lastOrNull()
            ?: face.getLandmark(FaceLandmark.NOSE_BASE)?.position
            ?: throw IllegalArgumentException("Nose landmark missing")

        // Sort by image x-coordinate so anatomical left/right naming and selfie mirroring
        // cannot silently swap the destination eye and mouth positions.
        val eyes = listOf(leftEye, rightEye).sortedBy { it.x }
        val mouth = listOf(mouthLeft, mouthRight).sortedBy { it.x }
        val source = listOf(eyes[0], eyes[1], nose, mouth[0], mouth[1])
        val target = listOf(
            PointF(38.2946f, 51.6963f), PointF(73.5318f, 51.5014f),
            PointF(56.0252f, 71.7366f), PointF(41.5493f, 92.3655f),
            PointF(70.7299f, 92.2041f)
        )
        val coefficientsX = solveAffine(source, target, true)
        val coefficientsY = solveAffine(source, target, false)
        val matrix = Matrix().apply {
            setValues(floatArrayOf(
                coefficientsX[0], coefficientsX[1], coefficientsX[2],
                coefficientsY[0], coefficientsY[1], coefficientsY[2],
                0f, 0f, 1f
            ))
        }
        val result = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return result
    }

    private fun solveAffine(src: List<PointF>, dst: List<PointF>, solveX: Boolean): FloatArray {
        val normal = Array(3) { DoubleArray(4) }
        for (i in src.indices) {
            val x = src[i].x.toDouble()
            val y = src[i].y.toDouble()
            val target = (if (solveX) dst[i].x else dst[i].y).toDouble()
            val row = doubleArrayOf(x, y, 1.0)
            for (r in 0..2) {
                for (c in 0..2) normal[r][c] += row[r] * row[c]
                normal[r][3] += row[r] * target
            }
        }
        // Gaussian elimination for the 3x3 normal-equation system.
        for (pivot in 0..2) {
            var best = pivot
            for (r in pivot + 1..2) if (kotlin.math.abs(normal[r][pivot]) > kotlin.math.abs(normal[best][pivot])) best = r
            val temp = normal[pivot]; normal[pivot] = normal[best]; normal[best] = temp
            val divisor = normal[pivot][pivot]
            require(kotlin.math.abs(divisor) > 1e-9) { "Facial landmarks are degenerate" }
            for (c in pivot..3) normal[pivot][c] /= divisor
            for (r in 0..2) if (r != pivot) {
                val factor = normal[r][pivot]
                for (c in pivot..3) normal[r][c] -= factor * normal[pivot][c]
            }
        }
        return floatArrayOf(normal[0][3].toFloat(), normal[1][3].toFloat(), normal[2][3].toFloat())
    }

    override fun close() = interpreter.close()
}
