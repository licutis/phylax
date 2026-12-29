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
        val path = alert.thumbnailPath ?: return Result.success()
        val baseUrl = withContext(Dispatchers.Main) {
            NetworkUtils.getInstance(applicationContext).bestKnownBaseUrl()
        }

        val bitmap = baseUrl?.let { SnapshotDownloader(applicationContext).download(it, path) }
        val notifier = FrigateNotifier(applicationContext)
        HomeWidgets.onAlert(applicationContext, alert, notifier.describeSubject(alert), bitmap)
        if (bitmap == null) return Result.success()
        // Don't resurrect a notification the user already swiped away.
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.activeNotifications.none { it.id == alert.id.hashCode() }) return Result.success()

        Log.d(TAG, "Re-posting ${alert.id} with snapshot")
        notifier.notify(alert, FrigateFcmService.tapAction(applicationContext), bitmap)
        return Result.success()
    }

    companion object {
        private const val TAG = "SnapshotRepost"

        fun enqueue(context: Context, payload: String) {
            val builder = OneTimeWorkRequestBuilder<SnapshotRepostWorker>()
                .setInputData(workDataOf(FcmReview.KEY_PAYLOAD to payload))
            // ponytail: expedited only on 12+; older releases would need a ForegroundInfo
            // (and a foreground-service type) for expedited work, so they get normal priority.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context).enqueue(builder.build())
        }
    }
}
