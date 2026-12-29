package com.asksakis.freegate.push

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.asksakis.freegate.notifications.FrigateNotifier
import com.asksakis.freegate.notifications.SnapshotDownloader
import com.asksakis.freegate.utils.NetworkUtils
import com.asksakis.freegate.widget.HomeWidgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Adds the snapshot to a push notification that was already posted text-only.
 * FCM gives `onMessageReceived` only seconds, so the (mTLS) image fetch happens here.
 * A failed fetch leaves the text notification as it is.
 */
class SnapshotRepostWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val payload = inputData.getString(FcmReview.KEY_PAYLOAD) ?: return Result.success()
        val alert = FcmReview.toAlert(
            mapOf("v" to FcmReview.VERSION, "kind" to FcmReview.KIND_REVIEW, FcmReview.KEY_PAYLOAD to payload),
        ) ?: return Result.success()
        val path = inputData.getString(KEY_THUMBNAIL_PATH) ?: alert.thumbnailPath ?: return Result.success()
        val description = inputData.getString(FcmReview.KEY_DESCRIPTION)?.takeIf { it.isNotBlank() }
        val also = inputData.getString(FcmReview.KEY_ALSO)
            ?.let { FcmReview.alsoSeenOn(mapOf(FcmReview.KEY_ALSO to it)) }
            .orEmpty()
        val keepExistingOnFailure = inputData.getBoolean(KEY_KEEP_EXISTING_ON_FAILURE, false)
        val baseUrl = withContext(Dispatchers.Main) {
            NetworkUtils.getInstance(applicationContext).bestKnownBaseUrl()
        }

        val bitmap = baseUrl?.let { SnapshotDownloader(applicationContext).download(it, path) }
        val notifier = FrigateNotifier(applicationContext)
        if (bitmap != null || !keepExistingOnFailure) {
            HomeWidgets.onAlert(applicationContext, alert, notifier.describeSubject(alert), bitmap)
        }
        if (bitmap == null) return Result.success()
        // Don't resurrect a notification the user already swiped away.
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.activeNotifications.none { it.id == alert.id.hashCode() }) return Result.success()

        Log.d(TAG, "Re-posting ${alert.id} with snapshot ($path)")
        notifier.notify(
            alert,
            FrigateFcmService.tapAction(applicationContext),
            snapshot = bitmap,
            description = description,
            alsoSeenOn = also,
        )
        return Result.success()
    }

    companion object {
        private const val TAG = "SnapshotRepost"
        private const val KEY_THUMBNAIL_PATH = "thumbnail_path"
        private const val KEY_KEEP_EXISTING_ON_FAILURE = "keep_existing_on_failure"

        fun enqueue(
            context: Context,
            payload: String,
            thumbnailPath: String? = null,
            description: String? = null,
            alsoRaw: String? = null,
            keepExistingOnFailure: Boolean = false,
        ) {
            val builder = OneTimeWorkRequestBuilder<SnapshotRepostWorker>()
                .setInputData(
                    workDataOf(
                        FcmReview.KEY_PAYLOAD to payload,
                        KEY_THUMBNAIL_PATH to thumbnailPath,
                        FcmReview.KEY_DESCRIPTION to description,
                        FcmReview.KEY_ALSO to alsoRaw,
                        KEY_KEEP_EXISTING_ON_FAILURE to keepExistingOnFailure,
                    ),
                )
            // ponytail: expedited only on 12+; older releases would need a ForegroundInfo
            // (and a foreground-service type) for expedited work, so they get normal priority.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context).enqueue(builder.build())
        }
    }
}
