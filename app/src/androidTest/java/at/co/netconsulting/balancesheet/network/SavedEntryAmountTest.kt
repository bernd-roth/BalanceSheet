package at.co.netconsulting.balancesheet.network

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedEntryAmountTest {
    private val repository = BalanceSheetRepository("http://localhost")

    @Test
    fun euroEntryLoadsItsSavedAmountsForEditing() {
        for (currency in listOf(JSONObject.NULL, null, "")) {
            val saved = JSONObject("""{"orderdate":"2026-01-15","income":"0.00","expense":"24.75"}""")
                .put("original_currency", currency)
            val entry = repository.parseEntryFromJson(saved)

            assertNull(entry.originalCurrency)
            assertEquals(24.75, entry.expense, 0.0)
            assertEquals(0.0, entry.income, 0.0)
        }
    }

    @Test
    fun convertedEntryLoadsItsOriginalAmountForEditing() {
        val saved = JSONObject(
            """{"orderdate":"2026-01-15","income":"12.50","expense":"0.00","original_income":"125.00","original_currency":"SEK"}"""
        )
        val entry = repository.parseEntryFromJson(saved)

        assertEquals("SEK", entry.originalCurrency)
        assertEquals(125.0, entry.originalIncome)
        assertEquals(12.5, entry.income, 0.0)
    }
}
