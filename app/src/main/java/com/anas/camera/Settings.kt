package com.anas.camera

import android.content.Context

/**
 * The analyst key and endpoint, kept on the phone only.
 *
 * There is deliberately no default provider. The contract notes say model names go stale
 * fast and that the free tier's terms in Egypt were never confirmed, so shipping a guess
 * would break his setup silently. He fills three fields, or he leaves them empty and the
 * local pipeline does the whole job as it always has.
 */
object Settings {
    private const val FILE = "anas_camera_settings"

    class Config(
        val baseUrl: String,
        val model: String,
        val key: String,
        val spaceUrl: String = "",
        val spaceToken: String = ""
    ) {
        fun usable(): Boolean = baseUrl.isNotBlank() && model.isNotBlank() && key.isNotBlank()

        /** The Space route is only offered when he has put one in: nothing is sent anywhere by default. */
        fun spaceUsable(): Boolean = spaceUrl.isNotBlank()
    }

    fun load(c: Context): Config {
        val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return Config(
            p.getString("baseUrl", "") ?: "",
            p.getString("model", "") ?: "",
            p.getString("key", "") ?: "",
            p.getString("spaceUrl", "") ?: "",
            p.getString("spaceToken", "") ?: ""
        )
    }

    fun save(c: Context, cfg: Config) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("baseUrl", cfg.baseUrl.trim())
            .putString("model", cfg.model.trim())
            .putString("key", cfg.key.trim())
            .putString("spaceUrl", cfg.spaceUrl.trim())
            .putString("spaceToken", cfg.spaceToken.trim())
            .apply()
    }
}
