package com.anas.camera

import org.json.JSONObject

/**
 * Layer 2: the numbers. A model never decides a parameter value; it only says what the
 * photo is and what each element needs, and this file turns that into caps the pipeline
 * already understands.
 *
 * Strictest wins: every element that asks for less brightening or less sharpening pulls the
 * whole frame back, because a photo is written once and an element cannot be re-done later.
 */
class Plan(
    val policy: String,
    val gainCap: Float,
    val skipCast: Boolean,
    val sharpenMul: Float,
    val note: String,
    val scene: String = Scene.GENERAL
) {
    companion object {
        /** No analyst: the caps the local path already uses. */
        fun local(): Plan = Plan("local", 99f, false, 1f, "")
    }
}

object Planner {

    private val POLICIES = mapOf(
        "bright direct daylight" to "daylight",
        "soft daylight" to "daylight",
        "overcast" to "daylight",
        "front lighting" to "daylight",
        "top lighting" to "daylight",
        "side lighting" to "daylight",
        "high dynamic range" to "daylight",
        "backlighting" to "daylight",
        "golden hour" to "warm",
        "artificial indoor" to "warm",
        "direct flash" to "warm",
        "blue hour" to "cool",
        "open shade" to "cool",
        "haze / fog" to "cool",
        "low light / dim indoor" to "dark",
        "night / city lights" to "dark",
        "coloured / neon" to "dark",
        "mixed lighting" to "dark"
    )

    /** How far a frame of this class may be lifted at all. A night frame stays night. */
    private fun policyCap(policy: String): Float = when (policy) {
        "dark" -> 1.18f
        "cool" -> 1.60f
        "warm" -> 1.50f
        else -> 1.40f
    }

    fun from(a: Analyst.Analysis, verdicts: List<Analyst.Verdict> = emptyList()): Plan {
        val policy = POLICIES[a.lighting.trim().lowercase()] ?: "daylight"
        var cap = policyCap(policy)

        // The model's own ceiling, but a frame it measured as underexposed while asking for
        // zero lift is contradicting itself: that zero means "unspecified", not "leave it dark".
        // A zero here means the model did not commit to a number, not "leave the frame dark":
        // reading it as a ceiling of 1.00x shut the tone lift off on most photos. Only a real
        // positive ceiling is applied; a frame measured as underexposed keeps the policy's own.
        var ev = a.maxEv
        if (ev <= 0.05 && a.exposure.equals("under", ignoreCase = true)) ev = 0.6
        if (ev > 0.05) cap = minOf(cap, Math.pow(2.0, ev.coerceIn(0.0, 2.0)).toFloat())

        // Element verdicts: the strictest ceiling wins.
        var sharpen = 1f
        val kept = ArrayList<String>()
        for (v in verdicts) {
            if (!v.present) continue
            kept.add(v.element)
            if (v.maxEv > 0.0) cap = minOf(cap, Math.pow(2.0, v.maxEv.coerceIn(0.0, 2.0)).toFloat())
            if (v.detail == "low") sharpen = minOf(sharpen, 0.85f)
            when (v.element) {
                "face", "eyes", "skin" -> sharpen = minOf(sharpen, 0.85f)
                "text" -> sharpen = minOf(sharpen, 0.80f)
            }
        }

        // Region ceilings from pass 1, for the elements that never got a specialised call.
        val regions = a.regions
        for (i in 0 until regions.length()) {
            val r = regions.optJSONObject(i) ?: continue
            if (!r.optBoolean("present", false)) continue
            when (r.optString("name", "").lowercase()) {
                "face", "eyes", "skin" -> sharpen = minOf(sharpen, 0.85f)
                "text" -> sharpen = minOf(sharpen, 0.80f)
            }
        }

        val elements = if (kept.isEmpty()) "" else " · " + kept.joinToString("+")

        // The scene decides which rules apply on top of the lighting class. Two rules so far,
        // both narrow enough to prove: a page always gets its colour cast corrected whatever
        // the light, and an outdoor frame keeps its sharpening under the sky-gradient ceiling.
        val scene = Scene.classify(a)
        var cast = policy == "dark"
        when (scene.type) {
            Scene.DOCUMENT -> cast = false
            Scene.OUTDOOR -> sharpen = minOf(sharpen, 0.95f)
        }

        val note = "المحلل: " + a.lighting + " · " + policy + " · " + scene.type + elements
        return Plan(policy, cap, cast, sharpen, note, scene.type)
    }

    fun describe(raw: JSONObject): String = raw.optString("lighting", "?")
}
