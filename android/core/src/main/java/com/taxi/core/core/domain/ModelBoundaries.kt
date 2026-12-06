package com.taxi.core.core.domain

import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.taxi.core.core.domain.AccountRole
import com.taxi.core.core.domain.OrderStatus

val UserAccount.accountRole: AccountRole
    get() = AccountRole.fromWire(role)

val RideOrder.orderStatus: OrderStatus
    get() = OrderStatus.fromWire(status)

