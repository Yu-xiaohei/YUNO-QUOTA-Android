package io.yuno.quota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSelectionTest {
    private val ids = listOf("a", "b", "c", "d", "e", "f", "g")

    @Test fun singleUsesOnlyItsConfiguredAccount() {
        assertEquals(listOf("c"), WidgetSelection.resolve(ids, listOf("c"), false))
        assertEquals(listOf("b"), WidgetSelection.resolve(ids, listOf("b"), false))
        assertTrue(WidgetSelection.resolve(ids, emptyList(), false).isEmpty())
        assertTrue(WidgetSelection.resolve(ids, listOf("deleted"), false).isEmpty())
        assertFalse(WidgetSelection.valid(listOf("a", "b"), false))
    }

    @Test fun overviewRequiresTwoToSixDistinctSources() {
        assertFalse(WidgetSelection.valid(listOf("a"), true))
        assertFalse(WidgetSelection.valid(listOf("a", "a"), true))
        assertFalse(WidgetSelection.valid(listOf("a", ""), true))
        assertTrue(WidgetSelection.valid(ids.take(2), true))
        assertTrue(WidgetSelection.valid(ids.take(6), true))
        assertFalse(WidgetSelection.valid(ids, true))
    }

    @Test fun overviewKeepsSelectionOrderWithoutAddingUnrelatedAccounts() {
        val saved = listOf("c", "deleted", "b", "c", "a")
        assertEquals(listOf("c", "b", "a"), WidgetSelection.resolve(ids, saved, true))
        assertTrue(WidgetSelection.resolve(listOf("c", "d"), saved, true).isEmpty())
        assertEquals(ids.take(6), WidgetSelection.resolve(ids, ids, true))
    }

    @Test fun progressRequiresARealDenominatorAndIsBounded() {
        assertNull(WidgetSelection.percent(13.85, null, "USD"))
        assertNull(WidgetSelection.percent(0.0, 0.0, "tokens"))
        assertNull(WidgetSelection.percent(Double.NaN, 1.0, "tokens"))
        assertEquals(42, WidgetSelection.percent(42.0, null, "%"))
        assertEquals(25, WidgetSelection.percent(5.0, 20.0, "tokens"))
        assertEquals(100, WidgetSelection.percent(30.0, 20.0, "tokens"))
        assertEquals(0, WidgetSelection.percent(-5.0, 20.0, "tokens"))
    }
}
