package com.bortho.sona.sync

import com.bortho.sona.sync.AccountRepository.Companion.normalizePhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNumberTest {
    @Test fun italianNumbersGetThePrefix() {
        assertEquals("+393331234567", normalizePhone("333 123 4567"))
        assertEquals("+393331234567", normalizePhone("+39 333-123-4567"))
        assertEquals("+393331234567", normalizePhone("0039 3331234567"))
    }

    @Test fun foreignNumbersAreKept() = assertEquals("+41791234567", normalizePhone("+41 79 123 45 67"))

    @Test fun rejectsGarbage() {
        assertNull(normalizePhone("+39 12"))
        assertNull(normalizePhone("+39+333123456"))
        assertNull(normalizePhone(""))
    }
}
