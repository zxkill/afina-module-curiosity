package dev.afina.modules.experiment_audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutcomeAuditTest {
    @Test fun emptyInputReportsNoData() {
        val s = OutcomeAudit.summarize("")
        assertEquals(0, s.total)
        assertEquals("Нет данных опытов: сравнивать нечего.", s.text())
        assertEquals(0, OutcomeAudit.summarize(" , ; \n ").total)
    }

    @Test fun mixedOutcomesAndRussianAliasesAreCounted() {
        val s = OutcomeAudit.summarize("success; подтверждено, falsified\nопровергнуто, insufficient_data, недостаточно_данных, execution_failure, сбой, странный")
        assertEquals(9, s.total)
        assertEquals(2, s.confirmed)
        assertEquals(2, s.falsified)
        assertEquals(2, s.insufficient)
        assertEquals(2, s.executionFailure)
        assertEquals(1, s.unknown)
        assertEquals(true, s.text().contains("Опытов: 9"))
    }

    @Test fun accessDeniedForAnonymousAndCloudAndAllowedLocally() {
        assertEquals("user_required", AccessPolicy.denyReason(null, false))
        assertEquals("local_only", AccessPolicy.denyReason("owner", true))
        assertNull(AccessPolicy.denyReason("owner", false))
    }
}
