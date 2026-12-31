package com.asksakis.freegate.push

import android.content.Context
import androidx.preference.PreferenceManager
import com.asksakis.freegate.notifications.FrigateAlertService
import com.asksakis.freegate.utils.ClientCertManager
import com.asksakis.freegate.utils.NetworkUtils
import com.asksakis.freegate.utils.OkHttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** "Service diagnostics" for the FCM build (plan D13): what the push path looks like right now. */
object PushDiagnostics {
    const val PREF_LAST_REG_MS = "push_last_registration_ms"
    const val PREF_LAST_REG_RESULT = "push_last_registration_result"
    const val PREF_FID_TAIL = "push_fid_tail"

    fun recordRegistration(context: Context, fidTail: String?, result: String) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putLong(PREF_LAST_REG_MS, System.currentTimeMillis())
            .putString(PREF_LAST_REG_RESULT, result)
            .apply { if (fidTail != null) putString(PREF_FID_TAIL, fidTail) }
            .apply()
    }

    /** Builds the report; the relay health line is fetched live over the mTLS client. */
    suspend fun report(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val now = System.currentTimeMillis()
        fun ago(ms: Long) = if (ms <= 0L) "never" else "${(now - ms) / 60_000} min ago"
        val baseUrl = withContext(Dispatchers.Main) { NetworkUtils.getInstance(context).bestKnownBaseUrl() }
        val health = baseUrl?.let { relayHealth(context, it) } ?: "no server configured"
        return buildString {
            appendLine("Transport: FCM (V1, Firebase Installation ID)")
            if (!PushBridge.isFirebaseConfigured(context)) {
                appendLine("Firebase: NOT CONFIGURED (add app/src/fcm/google-services.json and rebuild)")
            }
            appendLine("Installation ID: …${prefs.getString(PREF_FID_TAIL, null) ?: "not reported yet"}")
            appendLine("Endpoint: ${baseUrl ?: "none"}")
            appendLine("Client certificate: ${ClientCertManager.getInstance(context).getSavedAlias() ?: "none selected"}")
            appendLine()
            appendLine("Last registration: ${ago(prefs.getLong(PREF_LAST_REG_MS, 0L))}")
            appendLine("   result: ${prefs.getString(PREF_LAST_REG_RESULT, null) ?: "–"}")
            appendLine("Relay: $health")
            appendLine("Rules: ${if (CameraRules.loadRules(context) == null) "global (v1)" else "per camera (v2), ${CameraRules.loadGroups(context).size} overlap group(s)"}")
            appendLine()
            append("Last push received: ${ago(prefs.getLong(FrigateAlertService.PREF_LAST_ALERT_MS, 0L))}")
        }
    }

    private suspend fun relayHealth(context: Context, baseUrl: String): String = withContext(Dispatchers.IO) {
        val client = OkHttpClientFactory.build(
            baseUrl,
            ClientCertManager.getInstance(context),
            OkHttpClientFactory.Timeouts(connectSeconds = 5, readSeconds = 5),
        )
        try {
            client.newCall(Request.Builder().url("$baseUrl/push/health").build()).execute().use { r ->
                if (!r.isSuccessful) return@withContext "HTTP ${r.code}"
                val j = JSONObject(r.body?.string().orEmpty())
                "MQTT ${if (j.optBoolean("mqtt_connected")) "connected" else "DISCONNECTED"}, ${j.optInt("devices")} device(s) registered"
            }
        } catch (e: IOException) {
            "unreachable (${e.javaClass.simpleName})"
        } catch (e: JSONException) {
            "unexpected reply"
        }
    }
}
