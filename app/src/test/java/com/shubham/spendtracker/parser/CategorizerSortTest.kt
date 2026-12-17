package com.shubham.spendtracker.parser

import com.shubham.spendtracker.parser.Categorizer.clusterKeys
import com.shubham.spendtracker.parser.Categorizer.isAnonymousShop
import com.shubham.spendtracker.parser.Categorizer.payeeKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategorizerSortTest {
    private fun cat(m: String) = Categorizer.categorize(TxnType.DEBIT, m, "debited")

    @Test fun cutOffNamesJoinTheFullOne() {
        val keys = listOf("MSANKIT", "MSANKITSAJWANMIN", "MSANKITSAJWANMINISTRI", "CHAINANIAGROP", "CHAINANIAGROPRIVATELIMITED", "RAHUL").map { it.lowercase() }
        val m = clusterKeys(keys)
        assertEquals("msankitsajwanministri", m["msankit"])
        assertEquals("msankitsajwanministri", m["msankitsajwanmin"])
        assertEquals("chainaniagroprivatelimited", m["chainaniagrop"])
        assertEquals("rahul", m["rahul"])
    }

    @Test fun shortNamesAndUpiIdsAreNeverJoined() {
        val m = clusterKeys(listOf("ram", "ramesh", "rahul@ybl", "rahul@ybl2"))
        assertEquals("ram", m["ram"])
        assertEquals("rahul@ybl", m["rahul@ybl"])
    }

    @Test fun gatewayShopIdJoinsTheShopName() {
        assertEquals("yogabar", payeeKey("yogabar876531.rzp@rxairtel"))
        assertEquals("yogabar", payeeKey("Yogabar"))
        assertEquals("rahulsharma@okaxis", payeeKey("rahul.sharma@okaxis"))
    }

    @Test fun anonymousQrShopsAreRecognised() {
        listOf("q691880205@ybl", "paytmqr6zdvhd@ptys", "paytm.s26upcp@pty", "gpay-12190566913@okbizaxis", "pinelabs.10502981@pineaxis",
            "getepay.asbqrapp355518@icici", "bharatpe.9b0b0z1e0s182871@unitype", "boim-090052251356@boi", "paytmqr281005050101", "vyapar.169878061271", "mab.037326038050023").forEach { assertTrue(it, isAnonymousShop(it)) }
        listOf("rahul.sharma@okaxis", "upiswiggy@icici", "yogabar876531.rzp@rxairtel", "SWIGGY", null).forEach { assertFalse(it.toString(), isAnonymousShop(it)) }
    }

    @Test fun runTogetherUpiIdsStillGetTheirCategory() {
        assertEquals("Fuel", cat("policepetrolpumpkol"))
        assertEquals("Fuel", cat("shivpetrolpump@ybl"))
        assertEquals("Groceries", cat("dmartavenuesupermart.27186167@hdfcbank"))
        // Short keywords inside someone's ID mean nothing.
        assertEquals("Other", cat("gpay-12201120626@okbizaxis"))
    }

    @Test fun commonSmallShopsGetACategory() {
        assertEquals("Food", cat("M S SHEETAL FOODS"))
        assertEquals("Food", cat("M S THE OVEN"))
        assertEquals("Food", cat("Yogabar"))
        assertEquals("Shopping", cat("RELIANCE RETAIL LIMITED"))
        assertEquals("Shopping", cat("M/S.JYOTIRLING FURNITURES"))
        assertEquals("Bills & Recharge", cat("MYJIO"))
        assertEquals("Bills & Recharge", cat("DCCHG_-_ANNUALFE"))
    }
}
