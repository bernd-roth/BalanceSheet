package at.co.netconsulting.balancesheet.sync

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import at.co.netconsulting.balancesheet.data.IncomeExpense
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.UUID

internal interface PendingWritePersistence {
    fun readAll(): List<PendingWrite>
    fun replaceAll(writes: List<PendingWrite>): Boolean
}

internal class SharedPreferencesPendingWritePersistence(
    private val preferences: SharedPreferences
) : PendingWritePersistence {

    override fun readAll(): List<PendingWrite> = preferences
        .getString(KEY_PENDING_WRITES, null)
        ?.lineSequence()
        ?.filter(String::isNotBlank)
        ?.map(PendingWriteCodec::decode)
        ?.toList()
        ?: emptyList()

    @SuppressLint("UseKtx") // We need commit()'s result before promising that the input is saved.
    override fun replaceAll(writes: List<PendingWrite>): Boolean {
        val editor = preferences.edit()
        if (writes.isEmpty()) {
            editor.remove(KEY_PENDING_WRITES)
        } else {
            editor.putString(
                KEY_PENDING_WRITES,
                writes.joinToString(separator = "\n", transform = PendingWriteCodec::encode)
            )
        }
        return editor.commit()
    }

    companion object {
        const val PREFERENCES_NAME = "BalanceSheetPendingWrites"
        const val KEY_PENDING_WRITES = "pending_writes"
    }
}

/** FIFO outbox whose mutations are committed atomically. */
internal class PendingWriteOutbox(
    private val persistence: PendingWritePersistence
) {
    fun append(write: PendingWrite) = synchronized(OUTBOX_LOCK) {
        val updated = persistence.readAll() + write
        check(persistence.replaceAll(updated)) { "Could not save the pending change on this device" }
    }

    fun peek(): PendingWrite? = synchronized(OUTBOX_LOCK) {
        persistence.readAll().firstOrNull()
    }

    fun remove(queueId: String) = synchronized(OUTBOX_LOCK) {
        val current = persistence.readAll()
        val updated = current.filterNot { it.queueId == queueId }
        if (updated.size != current.size) {
            check(persistence.replaceAll(updated)) { "Could not remove the synchronized change" }
        }
    }

    fun count(): Int = synchronized(OUTBOX_LOCK) {
        persistence.readAll().size
    }

    private companion object {
        val OUTBOX_LOCK = Any()
    }
}

class PendingWriteStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        SharedPreferencesPendingWritePersistence.PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )
    private val outbox = PendingWriteOutbox(
        SharedPreferencesPendingWritePersistence(preferences)
    )

    fun enqueueAdd(entry: IncomeExpense, transactionId: String) {
        outbox.append(
            PendingWrite(
                queueId = UUID.randomUUID().toString(),
                type = PendingWriteType.ADD,
                transactionId = transactionId,
                entry = entry
            )
        )
    }

    fun enqueueUpdate(entry: IncomeExpense) {
        outbox.append(
            PendingWrite(
                queueId = UUID.randomUUID().toString(),
                type = PendingWriteType.UPDATE,
                transactionId = null,
                entry = entry
            )
        )
    }

    internal fun peek(): PendingWrite? = outbox.peek()

    internal fun remove(queueId: String) = outbox.remove(queueId)

    fun pendingCount(): Int = outbox.count()

    fun observePendingCount(): Flow<Int> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SharedPreferencesPendingWritePersistence.KEY_PENDING_WRITES) {
                trySend(pendingCount())
            }
        }

        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(pendingCount())
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()
}
