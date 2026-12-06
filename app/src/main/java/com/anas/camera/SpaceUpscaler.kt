package com.anas.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * The phone side of the Hugging Face Space.
 *
 * Nothing here runs on its own. It is called only when he taps, because the photo leaves the
 * phone: the caller shows him where it is going before this touches the network. The Space is
 * his own (space/app.py in this repo), so the queue is his too.
 *
 * Protocol, as the Space's Gradio build exposes it:
 *   POST /gradio_api/upload            -> the Space's path for the file
 *   POST /gradio_api/call/upscale      -> an event id
 *   GET  /gradio_api/call/upscale/<id> -> a server-sent stream carrying the result url
 */
object SpaceUpscaler {

    class Out(val bmp: Bitmap, val ms: Long, val model: String, val scale: Int)

    class Failed(val reason: String) : Exception(reason)

    fun upscale(
        src: Bitmap,
        base: String,
        token: String,
        scale: Int = 4,
        model: String = "RealESRGAN_x4plus",
        timeoutMs: Int = 240000,
        onStage: (String) -> Unit = {}
    ): Out {
        val t0 = System.currentTimeMillis()
        val root = base.trim().trimEnd('/').let { if (it.endsWith("/gradio_api")) it else "$it/gradio_api" }

        onStage("بعت الصورة للسيرفر")
        val remote = upload(root, src, token, timeoutMs)
        onStage("السيرفر بيرفع الدقة")
        val payload = JSONObject().apply {
            put(
                "data", JSONArray().apply {
                    put(JSONObject().put("path", remote).put("meta", JSONObject().put("_type", "gradio.FileData")))
                    put(scale)
                    put(model)
                    put(0.5)
                }
            )
        }
        val eventId = call(root, payload.toString(), token, timeoutMs)
        val url = poll(root, eventId, token, timeoutMs) ?: throw Failed("مفيش نتيجة من السيرفر")
        onStage("بستلم الصورة")
        val bytes = get(url, token, timeoutMs) ?: throw Failed("تنزيل النتيجة فشل")
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw Failed("النتيجة مش صورة")
        return Out(bmp, System.currentTimeMillis() - t0, model, scale)
    }

    private fun upload(root: String, src: Bitmap, token: String, timeoutMs: Int): String {
        val bos = ByteArrayOutputStream()
        src.compress(Bitmap.CompressFormat.JPEG, 95, bos)
        val body = bos.toByteArray()
        val boundary = "----anas" + UUID.randomUUID().toString().replace("-", "")
        val conn = (URL("$root/upload?upload_id=" + UUID.randomUUID().toString().replace("-", "")).openConnection() as HttpURLConnection)
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 20000
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        conn.outputStream.use { out ->
            out.write(("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray())
            out.write(body)
            out.write("\r\n--$boundary--\r\n".toByteArray())
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) throw Failed("الرفع فشل (" + code + ")")
        val arr = JSONArray(text)
        return arr.getString(0)
    }

    private fun call(root: String, payload: String, token: String, timeoutMs: Int): String {
        val conn = (URL("$root/call/upscale").openConnection() as HttpURLConnection)
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 20000
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("Content-Type", "application/json")
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        conn.outputStream.use { it.write(payload.toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) throw Failed("السيرفر رفض الطلب (" + code + ")")
        return JSONObject(text).getString("event_id")
    }

    /** The stream ends with the result; a cold Space can take a while to wake, so keep reading. */
    private fun poll(root: String, eventId: String, token: String, timeoutMs: Int): String? {
        val conn = (URL("$root/call/upscale/$eventId").openConnection() as HttpURLConnection)
        conn.connectTimeout = 20000
        conn.readTimeout = timeoutMs
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        try {
            BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data: ")) continue
                    val body = line.removePrefix("data: ").trim()
                    if (body.isEmpty() || body == "null") continue
                    val parsed = try { JSONArray(body) } catch (t: Throwable) { continue }
                    val first = parsed.optJSONObject(0) ?: continue
                    val url = first.optString("url", "")
                    if (url.isNotEmpty()) return url
                }
            }
        } catch (t: Throwable) {
            return null
        } finally {
            conn.disconnect()
        }
        return null
    }

    private fun get(url: String, token: String, timeoutMs: Int): ByteArray? {
        val conn = (URL(url).openConnection() as HttpURLConnection)
        conn.connectTimeout = 20000
        conn.readTimeout = timeoutMs
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        return try {
            if (conn.responseCode !in 200..299) null else conn.inputStream.use { it.readBytes() }
        } catch (t: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
