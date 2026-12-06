package com.chris.mingalarpar.feature.finance.domain
import com.taxi.core.models.TopUpRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
class CustomerDepositClassifierTest {
 @Test fun `customer and driver deposits share authorized review list`() {
 val rows=listOf(TopUpRecord(id="c",type="customer_deposit",status="pending",paymentMethod="WavePay"),TopUpRecord(id="d",status="pending",paymentMethod="KBZPay"))
 assertEquals(2,FinanceRecordClassifier.pendingDriverWalletDeposits(rows).size)
 }
 @Test fun `completed customer deposit remains in ordinary history`() {
 val row=TopUpRecord(id="c",type="customer_deposit",status="completed",paymentMethod="WavePay")
 assertEquals(listOf(row),FinanceRecordClassifier.normalHistory(listOf(row)))
 assertTrue(FinanceRecordClassifier.pendingDriverWalletDeposits(listOf(row)).isEmpty())
 }
 @Test fun `direct transfer never becomes customer bank approval`() {
 val row=TopUpRecord(type="customer_deposit",status="pending",paymentMethod="Direct Transfer")
 assertTrue(FinanceRecordClassifier.pendingDriverWalletDeposits(listOf(row)).isEmpty())
 }
 @Test fun `pending deposits cannot be evicted by 1000 row history cap`() {
 val history=(1..1005).map { index -> TopUpRecord(id="h$index",status="completed",timestamp=index.toLong()) }
 val pendingOld=TopUpRecord(id="p-old",type="deposit",status="pending",timestamp=1L)
 val pendingNew=TopUpRecord(id="p-new",type="customer_deposit",status="pending",timestamp=2L)
 val bounded=FinanceRecordClassifier.retainPendingWhenBounding(history + pendingOld + pendingNew, 1000)
 assertEquals(setOf("p-old","p-new"), FinanceRecordClassifier.pendingDriverWalletDeposits(bounded).map { it.id }.toSet())
 assertEquals(1002, bounded.size)
 }
}
