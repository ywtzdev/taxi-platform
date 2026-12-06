package com.chris.mingalarpar.ui.screens.admin

import com.taxi.core.core.domain.AccountRole
import com.chris.mingalarpar.repository.ManageUsersSearchRepository

internal data class ManageAccountActions(
    val canViewProfile: Boolean = false,
    val canResetPasscode: Boolean = false,
    val canBan: Boolean = false,
    val canDeleteAccount: Boolean = false,
    val canChangeRole: Boolean = false,
    val canResetVehicleClass: Boolean = false
)

internal object ManageAccountActionPolicy {
    fun actionsFor(operatorRole: String?, targetRole: String?): ManageAccountActions {
        if (ManageUsersSearchRepository.isShadowSuperAdminRole(targetRole)) {
            return ManageAccountActions()
        }

        val operatorIsSuperAdmin = ManageUsersSearchRepository.isShadowSuperAdminRole(operatorRole)
        val targetIsAdmin = AccountRole.fromWire(targetRole) == AccountRole.ADMIN
        return when (AccountRole.fromWire(operatorRole)) {
            AccountRole.ADMIN -> if (targetIsAdmin && !operatorIsSuperAdmin) ManageAccountActions(canViewProfile = true)
            else ManageAccountActions(
                canViewProfile = true,
                canResetPasscode = true,
                canBan = true,
                canDeleteAccount = true,
                canChangeRole = true,
                canResetVehicleClass = true
            )
            AccountRole.MONITOR -> {
                val maySupport = AccountRole.fromWire(targetRole) in setOf(AccountRole.DRIVER, AccountRole.CUSTOMER)
                ManageAccountActions(canViewProfile = true, canResetPasscode = maySupport, canBan = maySupport)
            }
            else -> ManageAccountActions()
        }
    }
}
