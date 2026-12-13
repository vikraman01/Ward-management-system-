package com.wardmanagement.app

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object InvestigationDates {
    private fun normalizedKey(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    private fun value(row: Map<String, String>, vararg aliases: String): String {
        val accepted = aliases.map(::normalizedKey).toSet()
        return row.entries.firstOrNull { normalizedKey(it.key) in accepted }?.value.orEmpty()
    }

    fun parseExpectedDate(value: String): LocalDate? {
        val raw = value.trim()
        if (raw.isBlank()) return null

        val candidates = listOf(raw.take(10), raw.substringBefore(' ')).distinct()
        val formats = listOf(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d/M/uuuu", Locale.ROOT),
            DateTimeFormatter.ofPattern("d-M-uuuu", Locale.ROOT),
            DateTimeFormatter.ofPattern("d.M.uuuu", Locale.ROOT),
            DateTimeFormatter.ofPattern("uuuu/M/d", Locale.ROOT),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.getDefault()),
            DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.getDefault())
        )
        for (candidate in candidates) {
            for (format in formats) {
                try {
                    return LocalDate.parse(candidate, format)
                } catch (_: Exception) {
                    // Try the next common spreadsheet date format.
                }
            }
        }

        // Excel's 1900 date system uses 1899-12-30 as the serial-date base.
        val serial = raw.toDoubleOrNull()?.toLong()
        if (serial != null && serial in 1..100000) {
            return try {
                LocalDate.of(1899, 12, 30).plusDays(serial)
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    fun isComplete(row: Map<String, String>): Boolean {
        val status = value(row, "Status").trim()
        return status.equals("Done", true) ||
            status.equals("Completed", true) ||
            status.equals("Report received", true)
    }

    fun isOverdue(row: Map<String, String>, today: LocalDate = LocalDate.now()): Boolean {
        if (isComplete(row)) return false
        val dueDate = parseExpectedDate(
            value(row, "Expected_Report_Date", "Expected Date", "Due_Date", "Due Date", "Report Due Date")
        ) ?: return false
        return dueDate.isBefore(today)
    }
}
