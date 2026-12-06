package com.chris.mingalarpar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.taxi.core.models.TripRecord
import com.chris.mingalarpar.repository.HistoryPagingRepository
import com.chris.mingalarpar.utils.ReceiptWalletSnapshot
import com.taxi.core.utils.TripAuditCodec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real platform org.json and actual production mapper. No backend requests. */
@RunWith(AndroidJUnit4::class)
class ReceiptWalletSnapshotInstrumentedTest {
    private fun fixture(): JSONObject = JSONObject(InstrumentationRegistry.getInstrumentation()
        .context.assets.open("wallet_settlement_fixture.json").bufferedReader().use { it.readText() })
    private fun label(raw: String) = ReceiptWalletSnapshot.label(raw, "0001", "order-1")

    @Test fun serverResponseUsesExactAmount() {
        val f = fixture()
        assertEquals("Wallet Balance: 32040304 Ks", label(f.getString("fareAuditJson")))
    }
    @Test fun storedTripDecodesTheSameAmount() {
        val f = fixture()
        val audit = TripAuditCodec.decode(f.getJSONObject("trip").getString("extraChargesMap"))
        assertEquals("Wallet Balance: 32040304 Ks", label(audit.fareAuditJson))
        assertEquals(0, audit.extraCounts["Toll"])
        assertFalse(audit.extraCounts.containsKey(TripAuditCodec.RESERVED_KEY))
    }
    @Test fun oldReceiptDoesNotInventZero() {
        for (raw in listOf("", "{}", "{\"version\":\"V14_FAST_ATOMIC\"}", "not-json")) {
            assertNull(label(raw))
        }
    }
    @Test fun wrongIdentityAndDocumentAreHidden() {
        val raw = fixture().getString("fareAuditJson")
        assertNull(ReceiptWalletSnapshot.label(raw, "0002", "order-1"))
        assertNull(ReceiptWalletSnapshot.label(raw, "0001", "other-order"))
        val edited = JSONObject(raw)
        edited.getJSONObject("driverWalletSnapshotV1").put("tripDocumentId", "other-trip")
        assertNull(label(edited.toString()))
    }
    @Test fun platformJsonPreservesLargeIntegerAndZero() {
        val edited = JSONObject(fixture().getString("fareAuditJson"))
        edited.getJSONObject("driverWalletSnapshotV1").put("amount", 9007199254740991L)
        assertEquals("Wallet Balance: 9007199254740991 Ks", label(edited.toString()))
        edited.getJSONObject("driverWalletSnapshotV1").put("amount", 0)
        assertEquals("Wallet Balance: 0 Ks", label(edited.toString()))
    }
    @Test fun missingAndStringAmountsAreNotCoerced() {
        val edited = JSONObject(fixture().getString("fareAuditJson"))
        edited.getJSONObject("driverWalletSnapshotV1").put("amount", "32040304")
        assertNull(label(edited.toString()))
        edited.getJSONObject("driverWalletSnapshotV1").remove("amount")
        assertNull(label(edited.toString()))
    }
    @Test fun historyMapperKeepsSnapshotWithoutWalletRead() {
        val f = fixture()
        val tripJson = f.getJSONObject("trip")
        val data = mutableMapOf<String, Any>()
        val keys = tripJson.keys()
        while (keys.hasNext()) { val key = keys.next(); data[key] = tripJson.get(key) }
        val method = HistoryPagingRepository::class.java.getDeclaredMethod(
            "mapTrip", Map::class.java, String::class.java)
        method.isAccessible = true
        val mapped = method.invoke(HistoryPagingRepository, data, f.getString("tripDocumentId")) as TripRecord
        assertEquals("order-1", mapped.id)
        assertEquals("0001", mapped.driverId)
        assertEquals("Wallet Balance: 32040304 Ks", ReceiptWalletSnapshot.label(mapped.fareAuditJson, mapped.driverId, mapped.id))
    }
}
