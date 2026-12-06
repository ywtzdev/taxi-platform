package com.christayza.pickuptaxi.core.error

import com.taxi.core.backend.V39BackendException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.error.AppFailure
import com.taxi.core.core.error.toAppFailure
import com.taxi.core.core.error.toUserMessage

class AppFailureTest {
    @Test
    fun activeOrderBlockServerCodePreservesExactBurmeseMessage() {
        val exact = "လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ"
        val err = V39BackendException(exact, "DRIVER_HAS_ACTIVE_ORDER")
        val failure = err.toAppFailure()
        assertTrue(failure is AppFailure.Validation)
        assertEquals(exact, failure.userMessage)
        assertEquals(exact, err.toUserMessage("fallback"))
    }
}
