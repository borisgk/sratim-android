package com.rus9n.sratim.core.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri

object PrivacyPolicyConfig {
    private const val TAG = "PrivacyPolicy"

    const val PRIVACY_POLICY_URL = "https://sratim.rus9n.com/privacy_policy.html"
    const val CONTACT_EMAIL = "bgkimel@gmail.com"

    val SUMMARY_POINTS: List<String> = listOf(
        "Sratim connects exclusively to your own self-hosted Sratim media server. The developer operates no telemetry, analytics, advertising, or user-account servers and collects no personal data or watch history.",
        "Saved server profiles and session tokens are encrypted locally on your device using Android Keystore (AES-256-GCM) and are sent only to the server origin you configure.",
        "Local LAN server discovery and QR code TV pairing run strictly on your local network (using ephemeral ECDH P-256 + AES-256-GCM encryption for QR pairing).",
        "On mobile devices, QR code scanning uses Google Play Services Code Scanner (without requesting CAMERA permission); Google ML Kit may collect standard SDK diagnostics and device/installation IDs under the Google Privacy Policy.",
        "For app updates, mobile devices query Google Play In-App Updates, and Android TV devices query the public GitHub Releases API over HTTPS."
    )

    /**
     * Attempts to open [PRIVACY_POLICY_URL] in an external browser.
     * Returns `true` if a browser activity handled the intent, or `false` if unavailable
     * (e.g. on Android TV devices without a web browser installed).
     */
    fun openInBrowser(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, PRIVACY_POLICY_URL.toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No browser available to open privacy policy URL", e)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open privacy policy URL", e)
            false
        }
    }
}
