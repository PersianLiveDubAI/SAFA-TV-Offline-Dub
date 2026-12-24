package com.safatv.offlinedub

import android.content.Context
import android.util.Base64
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.UUID

/**
 * Five-day local trial and RSA-signed, device-bound activation.
 * The private signing key must NEVER be included in the APK.
 */
object ActivationManager {
    private const val PREFS = "safa_trial_v2"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_START = "trial_start"
    private const val KEY_LAST_SEEN = "last_seen"
    private const val KEY_ACTIVATED = "activated"
    private const val TRIAL_MS = 5L * 24L * 60L * 60L * 1000L
    private const val PUBLIC_KEY_DER_B64 = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAqA4ujibtIB31uJm+jGWhnWwNVlsDhq66jfG02y4PZifP/3FxX4hjQsc3zRIeTw/oClXrTMBd00vGuL0kamCHvG2QNumOJewJWJoUBmZ9o9WsBMoD0FV7CFNpCNZKNhCXb/gmH/EHrq0rtCmugJO3GmBbSuE6/jV2WG6vtTWg5GfESdABBjyyuy6G1Th1X1dKgKHhuEKfsprqQyICLt6YKJ7ROWF3H0kFT3edb9o8XuCjGz2jEDiBGeNZ0jrFJbUrqn9JT59NpiWvQW5viaWD+0b9/HY/x7aVpSAFydLfW6rgeho7K+nnjK1Mnh7eV+reHFMqgHT+SMdRoaain0K6HQIDAQAB"

    data class State(val deviceId: String, val remainingMs: Long, val activated: Boolean) {
        val expired: Boolean get() = !activated && remainingMs <= 0L
        val remainingDays: Int get() = if (remainingMs <= 0) 0 else ((remainingMs + 86_399_999L) / 86_400_000L).toInt()
    }

    fun state(context: Context): State {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val device = p.getString(KEY_DEVICE, null) ?: UUID.randomUUID().toString().also {
            p.edit().putString(KEY_DEVICE, it).apply()
        }
        val nowWall = System.currentTimeMillis()
        val lastSeen = p.getLong(KEY_LAST_SEEN, nowWall)
        // Prevent simple clock rollback from extending the trial.
        val now = maxOf(nowWall, lastSeen)
        val start = p.getLong(KEY_START, now).also {
            if (!p.contains(KEY_START)) p.edit().putLong(KEY_START, it).apply()
        }
        p.edit().putLong(KEY_LAST_SEEN, now).apply()
        val activationExpiry = p.getLong("activation_expiry", 0L)
        val activated = p.getBoolean(KEY_ACTIVATED, false) && activationExpiry > now
        return State(device, if (activated) Long.MAX_VALUE else (TRIAL_MS - (now - start)).coerceAtLeast(0L), activated)
    }

    fun activate(context: Context, code: String): Boolean {
        val s = state(context)
        val parts = code.trim().split('.', limit = 2)
        if (parts.size != 2) return false
        val expiry = parts[0].toLongOrNull() ?: return false
        if (expiry <= System.currentTimeMillis()) return false
        val signatureBytes = try { Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) } catch (_: Exception) { return false }
        return try {
            val keyBytes = Base64.decode(PUBLIC_KEY_DER_B64, Base64.DEFAULT)
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(key)
            verifier.update("${s.deviceId}|${expiry}".toByteArray(Charsets.UTF_8))
            val valid = verifier.verify(signatureBytes)
            if (valid) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ACTIVATED, true).putLong("activation_expiry", expiry).apply()
            valid
        } catch (_: Exception) { false }
    }
}
