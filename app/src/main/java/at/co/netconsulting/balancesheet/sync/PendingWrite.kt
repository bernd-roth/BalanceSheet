package at.co.netconsulting.balancesheet.sync

import at.co.netconsulting.balancesheet.data.IncomeExpense
import at.co.netconsulting.balancesheet.enums.ExportTo
import at.co.netconsulting.balancesheet.enums.Location
import at.co.netconsulting.balancesheet.enums.Position
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Base64

internal enum class PendingWriteType {
    ADD,
    UPDATE
}

internal data class PendingWrite(
    val queueId: String,
    val type: PendingWriteType,
    val transactionId: String?,
    val entry: IncomeExpense
)

/**
 * A versioned, Android-independent codec for pending writes.
 *
 * The encoded value is a single Base64 line so the whole FIFO can be committed
 * atomically to SharedPreferences. Keeping this codec free of Android classes
 * also lets us verify that every user-entered field survives a restart.
 */
internal object PendingWriteCodec {
    private const val VERSION = 1
    private const val MAX_STRING_BYTES = 4 * 1024 * 1024

    fun encode(write: PendingWrite): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(VERSION)
            output.writeText(write.queueId)
            output.writeText(write.type.name)
            output.writeNullableText(write.transactionId)

            with(write.entry) {
                output.writeText(id)
                output.writeText(orderdate.toString())
                output.writeText(who)
                output.writeText(position.name)
                output.writeDouble(income)
                output.writeDouble(expense)
                output.writeText(location.name)
                output.writeText(comment)
                output.writeNullableText(createdAt?.toString())
                output.writeBoolean(taxable)
                output.writeText(exportTo.name)
                output.writeBoolean(isInfoOnly)
                output.writeNullableDouble(originalIncome)
                output.writeNullableDouble(originalExpense)
                output.writeNullableText(originalCurrency)
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(encoded: String): PendingWrite {
        val bytes = Base64.getDecoder().decode(encoded)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            require(version == VERSION) { "Unsupported pending-write version: $version" }

            val queueId = input.readText()
            val type = PendingWriteType.valueOf(input.readText())
            val transactionId = input.readNullableText()
            val entry = IncomeExpense(
                id = input.readText(),
                orderdate = LocalDate.parse(input.readText()),
                who = input.readText(),
                position = Position.valueOf(input.readText()),
                income = input.readDouble(),
                expense = input.readDouble(),
                location = Location.valueOf(input.readText()),
                comment = input.readText(),
                createdAt = input.readNullableText()?.let(LocalDateTime::parse),
                taxable = input.readBoolean(),
                exportTo = ExportTo.valueOf(input.readText()),
                isInfoOnly = input.readBoolean(),
                originalIncome = input.readNullableDouble(),
                originalExpense = input.readNullableDouble(),
                originalCurrency = input.readNullableText()
            )

            require(input.available() == 0) { "Unexpected data at end of pending write" }
            PendingWrite(queueId, type, transactionId, entry)
        }
    }

    private fun DataOutputStream.writeText(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_STRING_BYTES) { "Pending-write field is too large" }
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readText(): String {
        val length = readInt()
        require(length in 0..MAX_STRING_BYTES) { "Invalid pending-write field length: $length" }
        val bytes = ByteArray(length)
        readFully(bytes)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun DataOutputStream.writeNullableText(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeText(value)
    }

    private fun DataInputStream.readNullableText(): String? =
        if (readBoolean()) readText() else null

    private fun DataOutputStream.writeNullableDouble(value: Double?) {
        writeBoolean(value != null)
        value?.let(::writeDouble)
    }

    private fun DataInputStream.readNullableDouble(): Double? =
        if (readBoolean()) readDouble() else null
}
