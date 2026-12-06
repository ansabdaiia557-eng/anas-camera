package com.anas.camera

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Layer 1: the analyst. The prompt libraries drive this and nothing else - it reads the
 * photo and returns the contract's JSON, and it never returns a parameter value.
 *
 * The three libraries Anas sent were collapsed into the single contract in
 * docs/analyst-contract.md; the model gets that contract and the picture, nothing more.
 * The upscaling model is separate: it works on pixels and takes no prompt.
 */
object Analyst {

    class Analysis(
        val lighting: String,
        val confidence: Double,
        val maxEv: Double,
        val regions: JSONArray,
        val raw: String
    )

    private val PROMPT = """
أنت محلل صور. مهمتك وصف الصورة وقياسها فقط. ممنوع تقترح أرقام أو تعديلات أو خطوات معالجة.

أرجع JSON فقط بهذا الشكل، وكل الحقول مطلوبة، وأي قيمة مش متأكد منها تكون null:
{
  "lighting": one of the 18 classes,
  "lighting_confidence": 0.0,
  "subjects": [],
  "regions": [{"name": one of the region names, "present": true/false, "area_pct": 0,
               "targets": {"detail": "low|medium|high", "smoothing": "none|light|natural",
                           "saturation": "neutral|low|natural|high"},
               "protect": []}],
  "measurements": {"exposure": "under|correct|over", "contrast": "low|normal|high",
                   "white_balance": "cool|neutral|warm|mixed", "noise": "low|medium|high",
                   "sharpness": "soft|normal|sharp", "clipping_highlights_pct": 0,
                   "clipping_shadows_pct": 0},
  "intent": {"preserve_scene": true, "max_brighten_ev": 0.0, "allow_upscale": false},
  "notes": ""
}

التصنيفات المسموحة للإضاءة (18 فقط، بنفس النص الإنجليزي):
bright direct daylight, soft daylight, golden hour, blue hour, overcast, open shade,
backlighting, side lighting, front lighting, top lighting, low light / dim indoor,
night / city lights, artificial indoor, mixed lighting, direct flash, haze / fog,
high dynamic range, coloured / neon.

المناطق المسموحة: face, eyes, skin, hair, vegetation, sky, water, terrain, animal,
architecture, vehicle, clothing, furniture, electronics, food, materials, text.

قواعد ثابتة: الصورة الليلية تفضل ليلية. لا تخترع تفاصيل. لا تقترح تكبير. لا تقترح تحسين بشرة.
لو المنطقة مش واضحة، خلي القيمة null بدل التخمين. max_brighten_ev رقم بين 0 و 2.
""".trimIndent()

    fun run(src: Bitmap, cfg: Settings.Config, timeoutMs: Int = 30000): Analysis? {
        if (!cfg.usable()) return null
        val b64 = jpeg64(src)
        val content = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", "حلّل الصورة دي وأرجع JSON بس."))
            put(
                JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + b64))
            )
        }
        val body = JSONObject().apply {
            put("model", cfg.model)
            put("temperature", 0.1)
            put("response_format", JSONObject().put("type", "json_object"))
            put(
                "messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", PROMPT))
                    put(JSONObject().put("role", "user").put("content", content))
                }
            )
        }
        val text = post(cfg, body.toString(), timeoutMs) ?: return null
        return parse(text)
    }

    private fun jpeg64(src: Bitmap): String {
        val long = maxOf(src.width, src.height)
        val f = if (long > 900) 900.0 / long else 1.0
        val small = if (f < 1.0) {
            Bitmap.createScaledBitmap(src, (src.width * f).toInt(), (src.height * f).toInt(), true)
        } else src
        val bos = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 88, bos)
        if (small !== src) try { small.recycle() } catch (e: Throwable) {}
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    private fun post(cfg: Settings.Config, body: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        try {
            val base = cfg.baseUrl.trim().trimEnd('/')
            val url = URL(if (base.endsWith("/chat/completions")) base else base + "/chat/completions")
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer " + cfg.key)
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) return null
            val obj = JSONObject(text)
            val choices = obj.optJSONArray("choices") ?: return null
            val msg = choices.optJSONObject(0)?.optJSONObject("message") ?: return null
            return msg.optString("content", "").ifBlank { null }
        } catch (t: Throwable) {
            return null
        } finally {
            try { conn?.disconnect() } catch (e: Throwable) {}
        }
    }

    /** Never trust the shape of what came back: validate, and fall back rather than guess. */
    private fun parse(text: String): Analysis? {
        val json = try {
            val s = text.indexOf('{')
            val e = text.lastIndexOf('}')
            if (s < 0 || e <= s) return null
            JSONObject(text.substring(s, e + 1))
        } catch (t: Throwable) {
            return null
        }
        val lighting = json.optString("lighting", "").trim()
        if (lighting.isEmpty() || lighting == "null") return null
        val intent = json.optJSONObject("intent")
        val maxEv = intent?.optDouble("max_brighten_ev", 0.6) ?: 0.6
        val regions = json.optJSONArray("regions") ?: JSONArray()
        return Analysis(
            lighting = lighting,
            confidence = json.optDouble("lighting_confidence", 0.0),
            maxEv = if (maxEv.isNaN()) 0.6 else maxEv,
            regions = regions,
            raw = text
        )
    }
}
