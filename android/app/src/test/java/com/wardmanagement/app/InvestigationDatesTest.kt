package com.wardmanagement.app

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InvestigationDatesTest {
    @Test
    fun parsesIsoAndIndianDateFormats() {
        assertEquals(LocalDate.of(2026, 12, 13), InvestigationDates.parseExpectedDate("2026-12-13"))
        assertEquals(LocalDate.of(2026, 12, 13), InvestigationDates.parseExpectedDate("13/12/2026"))
        assertEquals(LocalDate.of(2026, 12, 13), InvestigationDates.parseExpectedDate("13-12-2026 08:30"))
    }

    @Test
    fun parsesExcelSerialDates() {
        assertEquals(LocalDate.of(2024, 1, 1), InvestigationDates.parseExpectedDate("45292"))
        assertEquals(LocalDate.of(2024, 1, 1), InvestigationDates.parseExpectedDate("45292.0"))
    }

    @Test
    fun incompleteTaskWithPastDueDateIsOverdue() {
        val task = mapOf("Expected_Report_Date" to "12/12/2026", "Status" to "Sample collected")
        assertTrue(InvestigationDates.isOverdue(task, LocalDate.of(2026, 12, 13)))
    }

    @Test
    fun completedTaskIsNeverOverdue() {
        val task = mapOf("Expected Date" to "2026-12-01", "Status" to "Report received")
        assertTrue(InvestigationDates.isComplete(task))
        assertFalse(InvestigationDates.isOverdue(task, LocalDate.of(2026, 12, 13)))
    }

    @Test
    fun missingOrInvalidDatesAreNotMarkedOverdue() {
        assertFalse(InvestigationDates.isOverdue(mapOf("Status" to "Pending"), LocalDate.of(2026, 12, 13)))
        assertFalse(
            InvestigationDates.isOverdue(
                mapOf("Expected_Report_Date" to "not a date", "Status" to "Pending"),
                LocalDate.of(2026, 12, 13)
            )
        )
    }
}
