package com.anas.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * The optional cloud step: real super-resolution or deblurring on a GPU that is not this phone.
 *
 * Contract: docs/cloud-contract.md. One request per photo, JPEG in, JPEG out, and every
 * failure returns null so the local pipeline runs instead. Nothing here decides a parameter;
 * the returned pixels are mixed in as a guide exactly the way the bundled model was.
 */
object CloudUpscale {

    class Out(val bmp: Bitmap, val ms: Long, val model: String)

    var lastReason = ""

    fun run(src: Bitmap, cfg: Settings.Config, task: String, scale: Int, timeoutMs: Int = 120000): Out? {
        lastReason = ""
        if (!cfg.cloudUsable()) { lastReason = "مفيش سيرفر متظبط"; return null }
        val base = cfg.cloudUrl.trim().trimEnd('/')
        val url = URL(if (base.endsWith("/v1/upscale")) base else base + "/v1/upscale")
        val jpeg = jpeg(src)
        val boundary = "----anas" + UUID.randomUUID().toString().replace("-", "")
        val body = multipart(boundary, jpeg, task, scale, cfg.appVersion)
        var conn: HttpURLConnection? = null
        val t0 = System.currentTimeMillis()
        try {
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (cfg.cloudKey.isNotBlank()) conn.setRequestProperty("X-App-Key", cfg.cloudKey)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code != 200) {
                lastReason = "السيرفر رد " + code
                return null
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp == null) {
                lastReason = "رد السيرفر مش صورة"
                return null
            }
            val ms = System.currentTimeMillis() - t0
            val model = conn.getHeaderField("X-Model") ?: "cloud"
            return Out(bmp, ms, model)
        } catch (t: Throwable) {
            lastReason = t.message ?: "فشل الاتصال"
            return null
        } finally {
            try { conn?.disconnect() } catch (e: Throwable) {}
        }
    }

    private fun jpeg(src: Bitmap): ByteArray {
        val long = maxOf(src.width, src.height)
        val f = if (long > 1600) 1600.0 / long else 1.0
        val small = if (f < 1.0) {
            Bitmap.createScaledBitmap(src, (src.width * f).toInt(), (src.height * f).toInt(), true)
        } else src
        val bos = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 90, bos)
        if (small !== src) try { small.recycle() } catch (e: Throwable) {}
        return bos.toByteArray()
    }

    private fun multipart(b: String, jpeg: ByteArray, task: String, scale: Int, ver: String): ByteArray {
        val bos = ByteArrayOutputStream()
        fun text(s: String) = bos.write(s.toByteArray())
        text("--$b\r\n")
        text("Content-Disposition: form-data; name=\"image\"; filename=\"in.jpg\"\r\n")
        text("Content-Type: image/jpeg\r\n\r\n")
        bos.write(jpeg)
        text("\r\n")
        for ((k, v) in listOf("task" to task, "scale" to scale.toString(), "max_side" to "0", "client_version" to ver)) {
            text("--$b\r\n")
            text("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
            text(v + "\r\n")
        }
        text("--$b--\r\n")
        return bos.toByteArray()
    }

    private fun InputStream.drain(): Unit = use { it.readBytes() }
}
