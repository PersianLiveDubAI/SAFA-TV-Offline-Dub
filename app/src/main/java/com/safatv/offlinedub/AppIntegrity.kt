package com.safatv.offlinedub

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

object AppIntegrity {
    /**
     * Pin the release certificate using -PSAFA_SIGNING_CERT_SHA256=<64 hex chars>.
     * Leave empty in debug builds. Sharing the original APK preserves its signature;
     * repackaging/re-signing with another certificate fails the check.
     */
    fun isTrusted(context: Context): Boolean {
        if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return true
        val expected = BuildConfig.SAFA_SIGNING_CERT_SHA256.trim()
            .replace(":", "").lowercase()
        // Release builds must be pinned explicitly. An empty value is not a
        // permissive fallback: it means the publisher forgot to configure signing.
        if (expected.isEmpty() || !expected.matches(Regex("[0-9a-f]{64}"))) return false
        return try {
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                val info = context.packageManager.getPackageInfo(
                    context.packageName, PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signingInfo = info.signingInfo ?: return false
                if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
                else signingInfo.signingCertificateHistory
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(
                    context.packageName, PackageManager.GET_SIGNATURES
                ).signatures
            }
            signatures.any { sig ->
                val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                digest.equals(expected, ignoreCase = true)
            }
        } catch (_: Exception) { false }
    }
}
