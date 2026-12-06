package com.chris.mingalarpar.core.error

import com.taxi.core.backend.V39BackendException
import io.appwrite.exceptions.AppwriteException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.error.AppFailure
import com.taxi.core.core.error.toAppFailure
import com.taxi.core.core.error.toUserMessage

class AppFailureTest {
    @Test
    fun networkErrorsAreRetryable() {
        val failure = IOException("connection reset").toAppFailure()
        assertTrue(failure is AppFailure.Network)
        assertTrue(failure.retryable)
    }

    @Test
    fun conflictsAreNotRetried() {
        val failure = IllegalStateException("409 already exists").toAppFailure()
        assertTrue(failure is AppFailure.Conflict)
        assertFalse(failure.retryable)
    }

    @Test
    fun validationMessageIsPreserved() {
        val failure = IllegalArgumentException("ဖုန်းနံပါတ် မမှန်ပါ။").toAppFailure()
        assertTrue(failure is AppFailure.Validation)
        assertTrue(failure.userMessage.contains("ဖုန်းနံပါတ်"))
    }

    @Test
    fun phoneRuleMessagesFromTheServerAreShownUnchanged() {
        val banned = "ဤဖုန်းနံပါတ်ကို အပြီးတိုင် ပိတ်ပင်ထားသဖြင့် အကောင့်အသစ် ဖွင့်၍မရပါ။"
        val viaDocuments = AppwriteException(banned, 403, "PHONE_PERMANENTLY_BANNED", null).toAppFailure("fallback")
        assertEquals(banned, viaDocuments.userMessage)
        val taken = "ဤဖုန်းနံပါတ်ဖြင့် အသုံးပြုနေသော အကောင့် ရှိပြီးသားဖြစ်၍ အကောင့်အသစ် ဖွင့်၍မရပါ။"
        val viaBusinessApi = V39BackendException(taken, "PHONE_ALREADY_REGISTERED").toAppFailure("fallback")
        assertEquals(taken, viaBusinessApi.userMessage)
        val other = AppwriteException("Permission denied", 403, "user_unauthorized", null).toAppFailure("fallback")
        assertTrue(other is AppFailure.Forbidden)
    }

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
