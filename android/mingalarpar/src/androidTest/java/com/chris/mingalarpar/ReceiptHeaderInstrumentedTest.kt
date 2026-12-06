package com.chris.mingalarpar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chris.mingalarpar.ui.components.dialog.TripReceiptHeader
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated real Compose header: no Maps, auth, orders or network. */
@RunWith(AndroidJUnit4::class)
class ReceiptHeaderInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    @Test fun faintWalletOccupiesTopLeftRowWithoutTitleOverlap() {
        compose.setContent { Box(Modifier.width(320.dp)) { TripReceiptHeader("Wallet - 32040304") } }
        compose.onNodeWithTag("receipt_wallet_watermark").assertTextEquals("Wallet - 32040304")
        val wallet = compose.onNodeWithTag("receipt_wallet_watermark").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("receipt_header_title").fetchSemanticsNode().boundsInRoot
        assertTrue("Wallet must be above the title", wallet.bottom <= title.top + 1f)
        assertTrue("Watermark belongs in left half", wallet.center.x < title.center.x)
    }
    @Test fun longBalanceAtLargeFontDoesNotOverlapTitle() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                Box(Modifier.width(320.dp)) { TripReceiptHeader("Wallet - 9007199254740991") }
            }
        }
        val wallet = compose.onNodeWithTag("receipt_wallet_watermark").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("receipt_header_title").fetchSemanticsNode().boundsInRoot
        assertTrue(wallet.bottom <= title.top + 1f)
    }
    @Test fun historicReceiptHasNoInventedWatermark() {
        compose.setContent { Box(Modifier.width(320.dp)) { TripReceiptHeader(null) } }
        compose.onNodeWithTag("receipt_wallet_watermark").assertDoesNotExist()
    }
}
