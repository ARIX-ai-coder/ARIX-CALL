package com.arixon.arixcall

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArixSignalSessionTrustTest {
    @Test fun acceptsMatchingPinnedAndSessionIdentity() {
        assertTrue(ArixSignalSessionTrust.isConsistent("identity-A", "identity-A", "session"))
    }

    @Test fun rejectsMissingPin() {
        assertFalse(ArixSignalSessionTrust.isConsistent("", "identity-A", "session"))
    }

    @Test fun rejectsMissingAcceptedIdentity() {
        assertFalse(ArixSignalSessionTrust.isConsistent("identity-A", "", "session"))
    }

    @Test fun rejectsMissingSession() {
        assertFalse(ArixSignalSessionTrust.isConsistent("identity-A", "identity-A", ""))
    }

    @Test fun rejectsStaleSessionAfterIdentityChange() {
        assertFalse(ArixSignalSessionTrust.isConsistent("identity-B", "identity-A", "old-session"))
    }
}
