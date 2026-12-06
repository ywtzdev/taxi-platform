package com.christayza.pickuptaxi.ui.screens.fakeorder

/**
 *
 * UI visibility, route access and FakeOrderApi share this exact identity policy.
 */
object FakeOrderAccess {
    private val allowedCreatorUserIds: Set<String> = setOf("0000", "0001")

    /**
     * Existing API/test contract expects a function.
     * Returned Set is read-only from callers' perspective.
     */
    fun creatorUserIds(): Set<String> = allowedCreatorUserIds

    fun canCreate(userId: String?): Boolean =
        userId?.trim() in allowedCreatorUserIds
}
