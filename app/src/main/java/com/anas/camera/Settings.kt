package com.anas.camera

import android.content.Context

/**
 * The analyst key and endpoint, kept on the phone only.
 *
 * The endpoint and the two model names are pre-filled with the ones measured working on his
 * Cloudflare account (no licence click, no card, free neuron allowance). He pastes the key
 * once. Clearing the fields puts the app back on the local pipeline alone, and nothing is
 * sent anywhere until a key is there.
 */
object Settings {
    private const val FILE = "anas_camera_settings"

    /** The OpenAI-compatible Workers AI endpoint for his account. */
    const val DEFAULT_BASE = "https://api.cloudflare.com/client/v4/accounts/8602802899c4d71c0feb9ca1958adb0b/ai/v1"

    /** Measured on his room photo: valid JSON, 6.8 s, 70 neurons. */
    const val DEFAULT_MODEL = "@cf/meta/llama-4-scout-17b-16e-instruct"

    /** Used when the primary returns prose, a cut-off object or a class outside the list. */
    const val DEFAULT_FALLBACK = "@cf/mistralai/mistral-small-3.1-24b-instruct"

    class Config(
        val baseUrl: String,
        val model: String,
        val key: String,
        val fallback: String = "",
        val spaceUrl: String = "",
        val spaceToken: String = "",
        val cloudUrl: String = "",
        val cloudKey: String = "",
        val appVersion: String = "v23"
    ) {
        fun usable(): Boolean = baseUrl.isNotBlank() && model.isNotBlank() && key.isNotBlank()

        /** Primary first, then the fallback, without duplicates and without blanks. */
        fun chain(): List<String> =
            listOf(model.trim(), fallback.trim()).filter { it.isNotEmpty() }.distinct()

        /** The Space route is only offered when he has put one in: nothing is sent anywhere by default. */
        fun spaceUsable(): Boolean = spaceUrl.isNotBlank()

        /** The cloud GPU step is off until he pastes a backend URL. */
        fun cloudUsable(): Boolean = cloudUrl.isNotBlank()
    }

    fun load(c: Context): Config {
        val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return Config(
            p.getString("baseUrl", DEFAULT_BASE) ?: DEFAULT_BASE,
            p.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL,
            p.getString("key", "") ?: "",
            p.getString("fallback", DEFAULT_FALLBACK) ?: DEFAULT_FALLBACK,
            p.getString("spaceUrl", "") ?: "",
            p.getString("spaceToken", "") ?: "",
            p.getString("cloudUrl", "") ?: "",
            p.getString("cloudKey", "") ?: "",
            p.getString("appVersion", "v23") ?: "v23"
        )
    }

    fun save(c: Context, cfg: Config) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("baseUrl", cfg.baseUrl.trim())
            .putString("model", cfg.model.trim())
            .putString("key", cfg.key.trim())
            .putString("fallback", cfg.fallback.trim())
            .putString("spaceUrl", cfg.spaceUrl.trim())
            .putString("spaceToken", cfg.spaceToken.trim())
            .putString("cloudUrl", cfg.cloudUrl.trim())
            .putString("cloudKey", cfg.cloudKey.trim())
            .putString("appVersion", cfg.appVersion.trim())
            .apply()
    }
}
