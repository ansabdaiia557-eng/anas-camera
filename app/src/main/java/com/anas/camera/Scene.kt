package com.anas.camera

import org.json.JSONObject

/**
 * What kind of picture is this.
 *
 * The lighting class says how dark a frame is, not what is in it, and a portrait and a street at
 * the same brightness do not want the same work. This sits between the analyst and the planner
 * and turns the analyst's own measured regions into a scene type.
 *
 * It only reports what the analyst actually measured. There is no text detector beyond the
 * analyst naming text, no motion-versus-defocus measurement, and no food or macro signal on this
 * hardware yet, so those scene types are not guessed here. A guess would put a document pipeline
 * on a night street, which is worse than having no document pipeline.
 */
class Scene(
    val type: String,
    val confidence: Double,
    val why: String
) {
    companion object {
        const val DOCUMENT = "document"
        const val PORTRAIT = "portrait"
        const val NIGHT = "night"
        const val OUTDOOR = "outdoor"
        const val GENERAL = "general"

        fun classify(a: Analyst.Analysis): Scene {
            val m = try {
                JSONObject(a.raw).optJSONObject("measurements")
            } catch (t: Throwable) {
                null
            }
            val soft = (m?.optString("sharpness", "") ?: "").equals("soft", ignoreCase = true)

            var face = 0
            var skin = 0
            var text = 0
            var sky = 0
            var nature = 0
            for (i in 0 until a.regions.length()) {
                val r = a.regions.optJSONObject(i) ?: continue
                if (!r.optBoolean("present", false)) continue
                val area = r.optInt("area_pct", 0)
                when (r.optString("name", "").lowercase()) {
                    "face", "eyes" -> face = maxOf(face, area)
                    "skin" -> skin = maxOf(skin, area)
                    "text" -> text = maxOf(text, area)
                    "sky" -> sky = maxOf(sky, area)
                    "vegetation", "terrain", "water", "animal" -> nature += area
                }
            }

            // A page is a page whatever the light is doing. Text has to win over everything,
            // because the document rules are the only ones that can ruin an ordinary photo.
            if (text >= 15) return Scene(DOCUMENT, 0.85, "text " + text + "%")

            // A face at a tenth of the frame or more is what the portrait rules are for. Skin
            // alone is not a portrait: a hand holding a phone is not a person to flatter.
            if (face >= 10) return Scene(PORTRAIT, 0.8, "face " + face + "%")

            val dark = a.lighting.contains("low light") || a.lighting.contains("night") ||
                a.lighting.contains("coloured") || a.lighting.contains("mixed")
            if (dark) return Scene(NIGHT, a.confidence, a.lighting)

            if (sky >= 15 || nature >= 50) {
                return Scene(OUTDOOR, 0.7, "sky " + sky + "% · nature " + nature + "%")
            }
            val conf = if (soft) 0.45 else 0.5
            return Scene(GENERAL, conf, a.lighting)
        }
    }
}
