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
 * Two passes, both model calls, both validated before anything downstream sees them:
 *   pass 1  the whole frame: lighting class, the 18-class measurements, the elements present.
 *   pass 2  one specialised prompt per element the first pass found, capped at two, asking
 *           that element's own question under that lighting class.
 *
 * A specialised prompt is chosen per element and lighting condition (see [elementPrompt]).
 * The model's answers never become numbers directly: Plan.kt turns them into caps.
 *
 * The chain is the primary model and then the fallback, both from Settings. A prose answer,
 * a truncated object or a lighting class outside the list counts as a failure, not a result.
 */
object Analyst {

    class Analysis(
        val lighting: String,
        val confidence: Double,
        val maxEv: Double,
        val regions: JSONArray,
        val exposure: String,
        val raw: String,
        val model: String
    )

    /** One element's specialised verdict. */
    class Verdict(
        val element: String,
        val present: Boolean,
        val detail: String,
        val smoothing: String,
        val saturation: String,
        val maxEv: Double,
        val model: String
    )

    private val LIGHTING = listOf(
        "bright direct daylight", "soft daylight", "golden hour", "blue hour", "overcast",
        "open shade", "backlighting", "side lighting", "front lighting", "top lighting",
        "low light / dim indoor", "night / city lights", "artificial indoor", "mixed lighting",
        "direct flash", "haze / fog", "high dynamic range", "coloured / neon"
    )

    private val REGIONS = listOf(
        "face", "eyes", "skin", "hair", "vegetation", "sky", "water", "terrain", "animal",
        "architecture", "vehicle", "clothing", "furniture", "electronics", "food",
        "materials", "text"
    )


    /**
     * The model names things the way people do ("door", "bed", "wall"), the pipeline has a
     * fixed vocabulary. This maps one onto the other so an element the first pass found still
     * gets its specialised question. It maps words, it never adds an element that was not seen.
     */
    private val SYNONYMS = mapOf(
        "bed" to "furniture", "sofa" to "furniture", "chair" to "furniture", "table" to "furniture",
        "desk" to "furniture", "cabinet" to "furniture", "wardrobe" to "furniture", "shelf" to "furniture",
        "curtain" to "furniture", "cushion" to "furniture", "pillow" to "furniture", "blanket" to "furniture",
        "door" to "architecture", "wall" to "architecture", "ceiling" to "architecture",
        "floor" to "architecture", "window" to "architecture", "building" to "architecture",
        "room" to "architecture", "interior" to "architecture", "stairs" to "architecture",
        "person" to "face", "man" to "face", "woman" to "face", "people" to "face",
        "human" to "face", "child" to "face", "portrait" to "face",
        "plant" to "vegetation", "tree" to "vegetation", "grass" to "vegetation",
        "leaf" to "vegetation", "leaves" to "vegetation", "flower" to "vegetation",
        "cloud" to "sky", "clouds" to "sky", "sun" to "sky", "sunset" to "sky",
        "sea" to "water", "river" to "water", "lake" to "water", "beach" to "water",
        "car" to "vehicle", "truck" to "vehicle", "bus" to "vehicle", "motorcycle" to "vehicle",
        "shirt" to "clothing", "dress" to "clothing", "jacket" to "clothing", "clothes" to "clothing",
        "phone" to "electronics", "laptop" to "electronics", "computer" to "electronics",
        "tv" to "electronics", "television" to "electronics", "screen" to "electronics",
        "book" to "text", "paper" to "text", "document" to "text", "sign" to "text", "writing" to "text",
        "rock" to "terrain", "mountain" to "terrain", "ground" to "terrain", "soil" to "terrain",
        "sand" to "terrain", "road" to "terrain", "street" to "terrain"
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
اكتب أسماء المناطق من القائمة دي حرفياً. أقصى 4 مناطق، والأهم بس.
""".trimIndent()

    /**
     * The specialised prompt: one element, one lighting condition, one question. It exists
     * because a whole-frame question about "quality" gets a generic answer, while a question
     * aimed at skin in dim indoor light gets an answer the planner can use.
     */
    private fun elementPrompt(element: String, lighting: String): String = """
أنت خبير في "$element" بالتحديد، في صورة إضاءتها "$lighting".
قيّم العنصر ده لوحده بس. متتكلمش عن باقي الصورة ومتقترحش تعديلات عليها.

أرجع JSON فقط:
{"element": "$element", "present": true/false, "detail": "low|medium|high",
 "smoothing": "none|light|natural", "saturation": "neutral|low|natural|high",
 "max_brighten_ev": 0.0, "protect": [], "note": ""}

- detail: قد إيه فيه تفاصيل حقيقية في العنصر (low = مفيش تفاصيل تستاهل حدة زيادة).
- smoothing: هل محتاج تنعيم (بشرة، سما) ولا لأ.
- saturation: هل لونه محتاج يتظبط ولا يتساب زي ما هو.
- max_brighten_ev: أقصى تفتيح للعنصر من غير ما يبان مصطنع، من 0 لـ 1.
- protect: أجزاء لازم تتساب زي ما هي بالظبط.
- لو العنصر مش موجود، أرجع "present": false وباقي القيم null.
""".trimIndent()

    /** Pass 1: the whole frame, primary model then fallback. */
    fun run(src: Bitmap, cfg: Settings.Config, timeoutMs: Int = 30000): Analysis? {
        if (!cfg.usable()) return null
        val b64 = jpeg64(src)
        for (model in cfg.chain()) {
            val body = JSONObject().apply {
                put("model", model)
                put("temperature", 0.1)
                // the endpoint's default cap is small enough to cut the object in half
                put("max_tokens", 800)
                put("response_format", JSONObject().put("type", "json_object"))
                put(
                    "messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", PROMPT))
                        put(
                            JSONObject().put("role", "user").put("content", imageContent("حلّل الصورة دي وأرجع JSON بس.", b64))
                        )
                    }
                )
            }
            val text = post(cfg, body.toString(), timeoutMs) ?: continue
            val a = parse(text, model)
            if (a != null) return a
        }
        return null
    }

    /** The elements the first pass reported, most of the frame first, capped. */
    fun topElements(a: Analysis, max: Int = 2): List<String> {
        val found = ArrayList<Pair<String, Int>>()
        val regions = a.regions
        for (i in 0 until regions.length()) {
            val r = regions.optJSONObject(i) ?: continue
            if (!r.optBoolean("present", false)) continue
            val raw = r.optString("name", "").trim().lowercase()
            val name = if (raw in REGIONS) raw else SYNONYMS[raw] ?: continue
            found.add(name to r.optInt("area_pct", 0))
        }
        return found.sortedByDescending { it.second }.map { it.first }.distinct().take(max)
    }

    /**
     * Pass 2: one specialised call per element, in parallel so the wall time stays near one
     * call. A failed or invalid element answer is dropped, not guessed at.
     */
    fun askElements(
        src: Bitmap,
        cfg: Settings.Config,
        lighting: String,
        elements: List<String>,
        timeoutMs: Int = 30000
    ): List<Verdict> {
        if (!cfg.usable() || elements.isEmpty()) return emptyList()
        val b64 = jpeg64(src)
        val out = arrayOfNulls<Verdict>(elements.size)
        val threads = elements.mapIndexed { idx, element ->
            Thread {
                out[idx] = askOne(cfg, element, lighting, b64, timeoutMs)
            }.apply { isDaemon = true; start() }
        }
        for (t in threads) {
            try { t.join(timeoutMs.toLong() + 500) } catch (e: Throwable) {}
        }
        return out.filterNotNull()
    }

    private fun askOne(
        cfg: Settings.Config,
        element: String,
        lighting: String,
        b64: String,
        timeoutMs: Int
    ): Verdict? {
        for (model in cfg.chain()) {
            val body = JSONObject().apply {
                put("model", model)
                put("temperature", 0.1)
                put("max_tokens", 300)
                put("response_format", JSONObject().put("type", "json_object"))
                put(
                    "messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", elementPrompt(element, lighting)))
                        put(
                            JSONObject().put("role", "user").put("content", imageContent("قيّم $element في الصورة دي. JSON بس.", b64))
                        )
                    }
                )
            }
            val text = post(cfg, body.toString(), timeoutMs) ?: continue
            val v = parseVerdict(text, element, model)
            if (v != null) return v
        }
        return null
    }

    private fun imageContent(ask: String, b64: String): JSONArray = JSONArray().apply {
        put(JSONObject().put("type", "text").put("text", ask))
        put(
            JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + b64))
        )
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
    private fun parse(text: String, model: String): Analysis? {
        val json = object_(text) ?: return null
        val lighting = json.optString("lighting", "").trim().lowercase()
        if (lighting !in LIGHTING) return null
        val intent = json.optJSONObject("intent")
        val maxEv = intent?.optDouble("max_brighten_ev", 0.6) ?: 0.6
        val regions = json.optJSONArray("regions") ?: JSONArray()
        return Analysis(
            lighting = lighting,
            confidence = json.optDouble("lighting_confidence", 0.0),
            maxEv = if (maxEv.isNaN()) 0.6 else maxEv,
            regions = regions,
            exposure = json.optJSONObject("measurements")?.optString("exposure", "") ?: "",
            raw = text,
            model = model
        )
    }

    private fun parseVerdict(text: String, element: String, model: String): Verdict? {
        val json = object_(text) ?: return null
        val present = if (json.has("present")) json.optBoolean("present", true) else true
        val detail = json.optString("detail", "").trim().lowercase()
        val smoothing = json.optString("smoothing", "").trim().lowercase()
        val saturation = json.optString("saturation", "").trim().lowercase()
        if (present) {
            if (detail !in setOf("low", "medium", "high")) return null
            if (smoothing !in setOf("none", "light", "natural")) return null
            if (saturation !in setOf("neutral", "low", "natural", "high")) return null
        }
        val ev = json.optDouble("max_brighten_ev", 0.0)
        return Verdict(
            element = element,
            present = present,
            detail = detail,
            smoothing = smoothing,
            saturation = saturation,
            maxEv = if (ev.isNaN()) 0.0 else ev.coerceIn(0.0, 2.0),
            model = model
        )
    }

    /** The object, or null: prose with no braces, or an object cut off before its last brace. */
    private fun object_(text: String): JSONObject? {
        val s = text.indexOf('{')
        val e = text.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return try {
            JSONObject(text.substring(s, e + 1))
        } catch (t: Throwable) {
            null
        }
    }
}
