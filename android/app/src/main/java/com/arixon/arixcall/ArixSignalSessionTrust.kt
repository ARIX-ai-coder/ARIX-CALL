package com.arixon.arixcall

/**
 * Pure trust gate for BLE mesh session activation.
 * A stored session alone is never proof that it belongs to the currently pinned key.
 */
internal object ArixSignalSessionTrust {
    fun isConsistent(pinnedIdentity: String, acceptedIdentity: String, serializedSession: String): Boolean =
        pinnedIdentity.isNotBlank() &&
            acceptedIdentity.isNotBlank() &&
            serializedSession.isNotBlank() &&
            pinnedIdentity == acceptedIdentity
}
