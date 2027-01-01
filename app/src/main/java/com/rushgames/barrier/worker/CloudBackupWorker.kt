package com.rushgames.barrier.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.Data
import com.google.firebase.auth.FirebaseAuth
import com.rushgames.barrier.data.repository.CloudSyncRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Periodic account-scoped backup. It never starts or modifies an enforcement session.
 * The worker is scheduled only after the user explicitly starts a successful manual sync.
 */
@HiltWorker
class CloudBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val auth: FirebaseAuth,
    private val cloudSyncRepository: CloudSyncRepository
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        // Bind queued work to the account that explicitly enabled cloud backup.
        val expectedUserId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure()
        if (!CloudBackupAccountPolicy.mayRun(expectedUserId, auth.currentUser?.uid)) return Result.success()

        return try {
            val result = cloudSyncRepository.syncUserDataToCloud(expectedUserId)
            if (result.isSuccess) Result.success() else Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_USER_ID = "cloud_backup_user_id"
    }
}

object CloudBackupWorkScheduler {
    private fun periodicWorkName(userId: String) = "barrier_periodic_cloud_backup_$userId"
    private fun retryWorkName(userId: String) = "barrier_cloud_backup_retry_$userId"

    fun schedule(context: Context, userId: String) {
        require(userId.isNotBlank())
        val request = PeriodicWorkRequestBuilder<CloudBackupWorker>(12, TimeUnit.HOURS)
            .setInputData(workData(userId))
            .setConstraints(networkConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            periodicWorkName(userId),
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /** Queue a retry when the initial user-requested backup fails or is offline. */
    fun scheduleRetry(context: Context, userId: String) {
        if (userId.isBlank()) return
        val request = OneTimeWorkRequestBuilder<CloudBackupWorker>()
            .setInputData(workData(userId))
            .setConstraints(networkConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            retryWorkName(userId),
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    private fun workData(userId: String) = Data.Builder()
        .putString(CloudBackupWorker.KEY_USER_ID, userId)
        .build()

    private fun networkConstraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()
}

/** Prevents queued work from crossing Firebase account boundaries after account changes. */
internal object CloudBackupAccountPolicy {
    fun mayRun(expectedUserId: String?, currentUserId: String?): Boolean =
        !expectedUserId.isNullOrBlank() && expectedUserId == currentUserId
}
