package com.smartschool.faceprototype

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores only normalized face embeddings, encrypted with an Android Keystore AES-GCM key. */
class FaceTemplateStore(context: Context) {
    data class Template(
        val id: String,
        val displayName: String,
        val embedding: FloatArray,
        val createdAt: Long,
        val modelVersion: String
    )

    private val file = File(context.filesDir, "face_templates_v1.enc")
    private val alias = "smartschool.face.templates.v1"
    companion object { const val MODEL_VERSION = "qualcomm-mobilefacenet-tflite-v0.69.0" }

    @Synchronized
    fun all(): List<Template> {
        if (!file.exists()) return emptyList()
        val plain = decrypt(file.readBytes())
        val array = JSONArray(String(plain, Charsets.UTF_8))
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val values = item.getJSONArray("embedding")
            val vector = FloatArray(values.length()) { values.getDouble(it).toFloat() }
            Template(item.getString("id"), item.getString("name"), vector, item.getLong("createdAt"), item.optString("modelVersion", "unknown"))
        }
    }

    @Synchronized
    fun save(id: String, displayName: String, embedding: FloatArray) {
        require(id.isNotBlank() && displayName.isNotBlank())
        require(embedding.isNotEmpty() && embedding.all { it.isFinite() })
        val existing = all().filterNot { it.id.equals(id.trim(), ignoreCase = true) }.toMutableList()
        existing.add(Template(id.trim(), displayName.trim(), embedding.copyOf(), System.currentTimeMillis(), MODEL_VERSION))
        val array = JSONArray()
        existing.forEach { template ->
            val vector = JSONArray()
            template.embedding.forEach { vector.put(it.toDouble()) }
            array.put(JSONObject()
                .put("id", template.id)
                .put("name", template.displayName)
                .put("createdAt", template.createdAt)
                .put("modelVersion", template.modelVersion)
                .put("embedding", vector))
        }
        val encrypted = encrypt(array.toString().toByteArray(Charsets.UTF_8))
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(encrypted)
        android.system.Os.rename(temp.absolutePath, file.absolutePath)
    }

    @Synchronized
    fun deleteAll() {
        if (file.exists() && !file.delete()) throw IllegalStateException("Could not delete the template file")
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plain)
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + encrypted
    }

    private fun decrypt(payload: ByteArray): ByteArray {
        require(payload.isNotEmpty()) { "Encrypted template file is empty" }
        val ivLength = payload[0].toInt() and 0xff
        require(ivLength in 12..16 && payload.size > 1 + ivLength) { "Encrypted template file is invalid" }
        val iv = payload.copyOfRange(1, 1 + ivLength)
        val ciphertext = payload.copyOfRange(1 + ivLength, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
