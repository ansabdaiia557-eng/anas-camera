package com.anas.camera

import org.json.JSONObject

/**
 * Layer 2: the numbers. A model never decides a parameter value; it only says what the
 * photo is, and this file turns that into caps the pipeline already understands.
 */
class Plan(
    val policy: String,
    val gainCap: Float,
    val skipCast: Boolean,
    val sharpenMul: Float,
    val note: String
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

    fun from(a: Analyst.Analysis): Plan {
        val policy = POLICIES[a.lighting.trim().lowercase()] ?: "daylight"
        var gainCap = when (policy) {
            "dark" -> 1.18f
            "cool" -> 1.60f
            "warm" -> 1.50f
            else -> 1.40f
        }
        // intent.max_brighten_ev is an absolute cap on top of the policy's
        val ev = a.maxEv.toFloat().coerceIn(0f, 2f)
        gainCap = minOf(gainCap, Math.pow(2.0, ev.toDouble()).toFloat())

        var sharpen = 1f
        // region ceilings: faces and text are never sharpened hard, and skin is never
        // smoothed into plastic
        val regions = a.regions
        for (i in 0 until regions.length()) {
            val r = regions.optJSONObject(i) ?: continue
            if (!r.optBoolean("present", false)) continue
            when (r.optString("name", "").lowercase()) {
                "face", "eyes", "skin" -> sharpen = minOf(sharpen, 0.85f)
                "text" -> sharpen = minOf(sharpen, 0.80f)
            }
        }
        val note = "المحلل: " + a.lighting + " · " + policy
        return Plan(policy, gainCap, policy == "dark", sharpen, note)
    }

    fun describe(raw: JSONObject): String = raw.optString("lighting", "?")
}
