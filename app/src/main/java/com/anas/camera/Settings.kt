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
        val appVersion: String = "v23",
        /** The bundled networks. On from the first photo: they are in the APK to be used. */
        val modelOn: Boolean = true,
        /** "auto" picks from the scene; anything else is a model id from SuperRes.MODELS. */
        val modelId: String = "auto",
        /** Preview-only 10x. Off means the viewfinder stops at the camera's own ceiling. */
        val zoom10x: Boolean = false,
        /** The live AI window and the third camera stream it needs. Off unless he asks for it. */
        val liveAi: Boolean = false
    ) {
        fun usable(): Boolean = baseUrl.isNotBlank() && model.isNotBlank() && key.isNotBlank()

        /** Primary first, then the fallback, without duplicates and without blanks. */
        fun chain(): List<String> =
            listOf(model.trim(), fallback.trim()).filter { it.isNotEmpty() }.distinct()
    }

    /**
     * The switch used to default to off, and an install that saved settings once carries that
     * old off with it. This turns it on one time, on every install, so the bundled networks
     * actually run on the first photo; after that the switch is his and nothing touches it.
     */
    private const val MIGRATION = "modelOnDefault2"

    fun load(c: Context): Config {
        val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!p.getBoolean(MIGRATION, false)) {
            p.edit().putBoolean("modelOn", true).putBoolean(MIGRATION, true).apply()
        }
        return Config(
            p.getString("baseUrl", DEFAULT_BASE) ?: DEFAULT_BASE,
            p.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL,
            p.getString("key", "") ?: "",
            p.getString("fallback", DEFAULT_FALLBACK) ?: DEFAULT_FALLBACK,
            p.getString("appVersion", "v23") ?: "v23",
            p.getBoolean("modelOn", true),
            p.getString("modelId", "auto") ?: "auto",
            p.getBoolean("zoom10x", false),
            p.getBoolean("liveAi", false)
        )
    }

    fun save(c: Context, cfg: Config) {        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("baseUrl", cfg.baseUrl.trim())
            .putString("model", cfg.model.trim())
            .putString("key", cfg.key.trim())
            .putString("fallback", cfg.fallback.trim())
            .putString("appVersion", cfg.appVersion.trim())
            .putBoolean("modelOn", cfg.modelOn)
            .putString("modelId", cfg.modelId)
            .putBoolean("zoom10x", cfg.zoom10x)
            .putBoolean("liveAi", cfg.liveAi)
            .apply()
    }

    fun saveModelId(c: Context, id: String) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("modelId", id).apply()
    }

    /** One measured tile of one model on this phone, or -1 if that model has never run here. */
    fun probeMs(c: Context, id: String): Long =
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong("probe_" + id, -1L)

    fun saveProbeMs(c: Context, id: String, ms: Long) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putLong("probe_" + id, ms).apply()
    }

    /** The last measured time the network took on this phone, or -1 if it has never run here. */
    fun modelMs(c: Context): Long =
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong("modelMs", -1L)

    fun saveModelMs(c: Context, ms: Long) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putLong("modelMs", ms).apply()
    }
}
