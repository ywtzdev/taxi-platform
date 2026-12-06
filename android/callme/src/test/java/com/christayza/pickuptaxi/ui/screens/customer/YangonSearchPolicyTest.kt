package com.christayza.pickuptaxi.ui.screens.customer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.ui.screens.customer.YangonSearchPolicy

class YangonSearchPolicyTest {
    @Test fun aliasesRetrieveActualBurmeseLandmarkNames() {
        for ((query, name) in listOf("Myanmar Plaza" to "မြန်မာပလာဇာ", "Shwedagon Pagoda" to "ရွှေတိဂုံဘုရား", "Yangon International Airport" to "ရန်ကုန်လေဆိပ်")) {
            assertEquals(0, YangonSearchPolicy.score(query, name))
            assertTrue(YangonSearchPolicy.queryExpansions(query).contains(YangonSearchPolicy.normalized(name)))
            assertTrue(YangonSearchPolicy.names(name).contains(YangonSearchPolicy.normalized(query)))
        }
    }
    @Test fun burmesePrefixAndEnglishAliases() {
        for (name in listOf("လှည်းတန်း", "လှည်းကူးမြို့", "လှိုင်", "လှိုင်သာယာ"))
            assertEquals(1, YangonSearchPolicy.score("လှ", name))
        assertEquals(0, YangonSearchPolicy.score("HLE DAN", "လှည်းတန်း"))
        assertEquals(0, YangonSearchPolicy.score("hlaingthayar", "လှိုင်သာယာ"))
        assertEquals(-1, YangonSearchPolicy.score("ဆူး", "လှိုင်"))
    }
    @Test fun savedFirstDoesNotReadRegionalData() = runBlocking {
        var calls = 0
        assertEquals(listOf("company-pin"), YangonSearchPolicy.savedFirst(listOf("company-pin")) { calls++; listOf("public-pin") })
        assertEquals(0, calls)
        assertEquals(listOf("public-pin"), YangonSearchPolicy.savedFirst(emptyList<String>()) { calls++; listOf("public-pin") })
        assertEquals(1, calls)
    }
    @Test fun normalizationPreservesBurmeseCombiningMarks() {
        assertNotEquals(YangonSearchPolicy.normalized("လ"), YangonSearchPolicy.normalized("လှ"))
        assertEquals("09123", YangonSearchPolicy.normalized("၀၉ ၁၂၃"))
    }
    @Test fun importantPlacesRankAboveDuplicateBusStops() {
        assertTrue(YangonSearchPolicy.importance("လှိုင်", "ရန်ကုန်တိုင်း • suburb") >
            YangonSearchPolicy.importance("လှည်းကူး တာဆုံ မှတ်တိုင်", "ရန်ကုန်တိုင်း • bus_stop"))
    }
    @Test fun airportQueryIncludesAndPromotesTheActualTerminal() {
        val terminal = "Yangon International Airport Terminal 3"
        assertEquals(0, YangonSearchPolicy.score("ရန်ကုန်လေဆိပ်", terminal))
        assertTrue(YangonSearchPolicy.queryExpansions("Yangon Airport").contains(YangonSearchPolicy.normalized(terminal)))
        assertTrue(YangonSearchPolicy.importance(terminal, "ရန်ကုန်တိုင်း • နေရာ") > YangonSearchPolicy.importance("ရန်ကုန်လေဆိပ်", "ရန်ကုန်တိုင်း • information"))
    }
}
