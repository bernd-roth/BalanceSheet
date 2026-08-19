package at.co.netconsulting.balancesheet.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import at.co.netconsulting.balancesheet.network.BalanceSheetRepository
import at.co.netconsulting.general.StaticFields

class OfflineSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = PendingWriteStore(applicationContext)
        val repository = createRepository()

        return try {
            while (!isStopped) {
                val pendingWrite = store.peek() ?: return Result.success()
                val sent = when (pendingWrite.type) {
                    PendingWriteType.ADD -> repository.addEntry(
                        pendingWrite.entry,
                        requireNotNull(pendingWrite.transactionId)
                    )
                    PendingWriteType.UPDATE -> repository.updateEntry(pendingWrite.entry)
                }

                if (!sent) return Result.retry()
                store.remove(pendingWrite.queueId)
            }
            Result.retry()
        } catch (_: Exception) {
            // Keep the item in the outbox. WorkManager will apply exponential
            // backoff and wait for its network constraint before trying again.
            Result.retry()
        }
    }

    private fun createRepository(): BalanceSheetRepository {
        val preferences = applicationContext.getSharedPreferences(
            "BalanceSheetPrefs",
            Context.MODE_PRIVATE
        )
        val serverIp = preferences.getString(
            StaticFields.SP_INTERNET_ADDRESS,
            "balancesheet.duckdns.org"
        ) ?: "balancesheet.duckdns.org"
        val serverPort = preferences.getString(StaticFields.SP_PORT, "8080") ?: "8080"
        val baseUrl = "${StaticFields.PROTOCOL}$serverIp${StaticFields.COLON}$serverPort"
        return BalanceSheetRepository(baseUrl)
    }
}
