package io.github.brunohp89.portfolio.ui

import io.github.brunohp89.portfolio.ui.accounts.parseItalianAmount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Same rules as the PWA's parseAmount: decimal comma only, dots only as thousands separators. */
class AmountTest {
    @Test fun valid() {
        assertEquals(1250.5, parseItalianAmount("1250,50")!!, 1e-9)
        assertEquals(1250.5, parseItalianAmount("1.250,50")!!, 1e-9)
        assertEquals(-300.0, parseItalianAmount("-300")!!, 1e-9)
        assertEquals(-300.0, parseItalianAmount("−300")!!, 1e-9)
        assertEquals(1234567.0, parseItalianAmount("1.234.567")!!, 1e-9)
        assertEquals(12.0, parseItalianAmount(" 12 € ")!!, 1e-9)
    }

    @Test fun refusedLikeThePwa() {
        assertNull(parseItalianAmount("1250.50"))
        assertNull(parseItalianAmount("12,5,1"))
        assertNull(parseItalianAmount("abc"))
        assertNull(parseItalianAmount(""))
    }
}
