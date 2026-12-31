package com.asksakis.freegate.push

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.asksakis.freegate.utils.ClientCertManager
import com.asksakis.freegate.utils.NetworkUtils
import com.asksakis.freegate.utils.OkHttpClientFactory
import com.google.android.gms.tasks.Tasks
import com.google.firebase.installations.FirebaseInstallations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Registers this device's Firebase Installation ID with the relay (`POST <server>/push/register`). The
 * request goes through the same mTLS client as everything else; the relay identifies the
 * device by the client-certificate subject Caddy forwards, not by anything in the body.
 * Carries this phone's notification settings (see [DevicePrefs]), which the relay enforces.
 * Re-run on every app launch, so it doubles as the relay's staleness heartbeat.
 */
class PushRegisterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!PushBridge.isFirebaseConfigured(applicationContext)) {
            Log.w(TAG, "Firebase not configured (missing app/src/fcm/google-services.json)")
            PushDiagnostics.recordRegistration(
                applicationContext,
                fidTail = null,
                result = "not configured (missing google-services.json)",
            )
            return Result.failure()
        }
        // NetworkUtils publishes LiveData from its constructor, which must happen on main.
        val baseUrl = withContext(Dispatchers.Main) {
            NetworkUtils.getInstance(applicationContext).bestKnownBaseUrl()
        }
        if (baseUrl == null) {
            Log.i(TAG, "No server configured; nothing to register with")
            return Result.success()
        }
        // FCM V1 (firebase_messaging_installation_id_enabled): the relay addresses this device
        // by its Firebase Installation ID with `fid=`. This worker must NOT call register():
        // a successful register() fires onRegistered, which enqueues this worker, so calling
        // it here loops forever (seen on the Pixel, one cycle every ~2 s). register() lives
        // in PushBridge.sync; this only reads the FID and reports it.
        // Blocking is fine here: doWork runs off the main thread.
        val fid: String = try {
            Tasks.await(FirebaseInstallations.getInstance().id, 30, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            // Firebase Installations couldn't produce an ID yet (offline, updating).
            Log.w(TAG, "Installation ID unavailable (${e.cause?.message}); will retry")
            return Result.retry()
        } catch (e: TimeoutException) {
            Log.w(TAG, "Installation ID timed out; will retry")
            return Result.retry()
        }
        val body = JSONObject()
            .put("fid", fid)
            .put("label", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("prefs", DevicePrefs.forRelay(applicationContext))
            .toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("$baseUrl/push/register").post(body).build()
        val client = OkHttpClientFactory.build(
            baseUrl,
            ClientCertManager.getInstance(applicationContext),
            OkHttpClientFactory.Timeouts(connectSeconds = 10, readSeconds = 10),
        )
        return try {
            client.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> {
                        PushDiagnostics.recordRegistration(applicationContext, fid.takeLast(6), "OK (HTTP ${response.code})")
                        Log.i(TAG, "Registered FID …${fid.takeLast(6)} with $baseUrl")
                        Result.success()
                    }
                    // 4xx won't fix itself by retrying (403 = no client cert accepted).
                    response.code in 400..499 -> {
                        PushDiagnostics.recordRegistration(applicationContext, fid.takeLast(6), "refused (HTTP ${response.code})")
                        Log.w(TAG, "Relay refused registration: HTTP ${response.code}")
                        Result.failure()
                    }
                    else -> {
                        PushDiagnostics.recordRegistration(applicationContext, fid.takeLast(6), "relay error (HTTP ${response.code}), retrying")
                        Log.w(TAG, "Relay error HTTP ${response.code}; will retry")
                        Result.retry()
                    }
                }
            }
        } catch (e: IOException) {
            // Network/TLS failure: WorkManager retries with backoff once connectivity is back.
            PushDiagnostics.recordRegistration(applicationContext, fid.takeLast(6), "unreachable (${e.javaClass.simpleName}), retrying")
            Log.w(TAG, "Registration failed (${e.javaClass.simpleName}: ${e.message}); will retry")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "PushRegister"
        private const val WORK_NAME = "push-register"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<PushRegisterWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                // With REPLACE, a burst of settings changes collapses into one request.
                .setInitialDelay(2, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
