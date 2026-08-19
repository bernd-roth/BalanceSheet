package at.co.netconsulting.balancesheet.sync

import at.co.netconsulting.balancesheet.data.IncomeExpense
import at.co.netconsulting.balancesheet.enums.ExportTo
import at.co.netconsulting.balancesheet.enums.Location
import at.co.netconsulting.balancesheet.enums.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class PendingWriteOutboxTest {

    @Test
    fun codecPreservesConfirmedConversionAndEveryEntryField() {
        val write = PendingWrite(
            queueId = "queue-äöü",
            type = PendingWriteType.UPDATE,
            transactionId = null,
            entry = IncomeExpense(
                id = "42",
                orderdate = LocalDate.of(2026, 8, 19),
                who = "Julia & Bernd",
                position = Position.finanzamt,
                income = 123.45,
                expense = 0.0,
                location = Location.Stipcakgasse_8,
                comment = "Offline for several days — keep this input",
                createdAt = LocalDateTime.of(2026, 8, 19, 12, 34, 56),
                taxable = true,
                exportTo = ExportTo.both,
                isInfoOnly = true,
                originalIncome = 145.67,
                originalExpense = null,
                originalCurrency = "USD"
            )
        )

        val restored = PendingWriteCodec.decode(PendingWriteCodec.encode(write))

        assertEquals(write, restored)
        assertEquals(123.45, restored.entry.income, 0.0)
        assertEquals(145.67, restored.entry.originalIncome!!, 0.0)
        assertEquals("USD", restored.entry.originalCurrency)
    }

    @Test
    fun multipleWritesSurviveRecreationAndRemainFifo() {
        val persistence = EncodedMemoryPersistence()
        val first = pendingWrite("first", PendingWriteType.ADD, "transaction-1")
        val second = pendingWrite("second", PendingWriteType.UPDATE, null)

        PendingWriteOutbox(persistence).apply {
            append(first)
            append(second)
        }

        // A new outbox instance models the app process being recreated days later.
        val recreated = PendingWriteOutbox(persistence)
        assertEquals(2, recreated.count())
        assertEquals(first, recreated.peek())

        recreated.remove(first.queueId)
        assertEquals(second, recreated.peek())

        recreated.remove(second.queueId)
        assertEquals(0, recreated.count())
        assertNull(recreated.peek())
    }

    @Test
    fun failedDeviceCommitDoesNotPretendTheWriteWasSaved() {
        val persistence = EncodedMemoryPersistence(failWrites = true)
        val outbox = PendingWriteOutbox(persistence)

        assertThrows(IllegalStateException::class.java) {
            outbox.append(pendingWrite("not-saved", PendingWriteType.ADD, "transaction-2"))
        }
        assertEquals(0, outbox.count())
    }

    private fun pendingWrite(
        queueId: String,
        type: PendingWriteType,
        transactionId: String?
    ) = PendingWrite(
        queueId = queueId,
        type = type,
        transactionId = transactionId,
        entry = IncomeExpense(
            id = if (type == PendingWriteType.UPDATE) "99" else "",
            orderdate = LocalDate.of(2026, 8, 19),
            who = "Bernd",
            position = Position.essen,
            expense = 12.34,
            location = Location.Hollgasse_1_1,
            comment = queueId,
            exportTo = ExportTo.auto
        )
    )

    private class EncodedMemoryPersistence(
        private val failWrites: Boolean = false
    ) : PendingWritePersistence {
        private var encodedWrites = emptyList<String>()

        override fun readAll(): List<PendingWrite> =
            encodedWrites.map(PendingWriteCodec::decode)

        override fun replaceAll(writes: List<PendingWrite>): Boolean {
            if (failWrites) return false
            encodedWrites = writes.map(PendingWriteCodec::encode)
            return true
        }
    }
}
