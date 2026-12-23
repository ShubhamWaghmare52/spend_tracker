package com.shubham.spendtracker.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PayeeNamesTest {
    private fun d(raw: String?) = PayeeNames.display(raw)

    @Test fun capitalsBecomeTitleCase() {
        assertEquals("Swiggy", d("SWIGGY"))
        assertEquals("Rahul Sharma", d("RAHUL SHARMA"))
    }

    @Test fun companyEndingsGo() {
        assertEquals("Airtel Payments Bank", d("AIRTEL PAYMENTS BANK LIMI"))
        assertEquals("Airtel Payments Bank", d("AIRTEL PAYMENTS BANK LIMITED"))
        assertEquals("Zomato", d("ZOMATO PVT LTD"))
        assertEquals("Bundl Technologies", d("BUNDL TECHNOLOGIES PRIVATE LIMITED"))
        assertEquals("L&T Finance", d("L&TFINANCELIMITED"))
    }

    @Test fun theSurnameLimStays() {
        assertEquals("Jason Lim", d("JASON LIM"))
        assertEquals("Airtel Payments Bank", d("AIRTEL PAYMENTS BANK LIM"))
        assertEquals("Bundl Technologies", d("BUNDL TECHNOLOGIES PVT LIM"))
        assertEquals("Reliance Retail", d("RELIANCE RETAIL LIM"))
        assertEquals("Swiggy", d("SWIGGY LIM"))
    }

    @Test fun cardStarGoes() {
        assertEquals("Anthropic Claude Sub", d("ANTHROPIC* CLAUDE SUB"))
    }

    @Test fun acronymsStayInCapitals() {
        assertEquals("HDFC Bank", d("HDFC BANK LTD"))
        assertEquals("IRCTC", d("IRCTC"))
    }

    @Test fun mixedCaseIsLeftAlone() {
        assertEquals("Amazon Pay India", d("Amazon Pay India"))
        assertEquals("McDonald's", d("McDonald's"))
    }

    @Test fun upiIdsReadAsNames() {
        assertEquals("Rahul K", d("rahul.k@okaxis"))
        assertEquals("Priya Menon", d("priya_menon@oksbi"))
        assertEquals("UPI ••3210", d("9876543210@ybl"))
        // Nothing name-like: keep the ID.
        assertEquals("paytmqr281005050101@paytm", d("paytmqr281005050101@paytm"))
        assertEquals("q12@ybl", d("q12@ybl"))
    }

    @Test fun nothingStaysNothing() {
        assertNull(d(null))
        assertNull(d("  "))
    }

    @Test fun neverStripsToNothing() {
        assertEquals("Limited", d("LIMITED"))
    }

    @Test fun gatewayShopIdsReadAsTheShop() {
        assertEquals("District by Zomato", d("districtbyzomat725722.rzp@hdfcbank"))
        assertEquals("Yogabar", d("yogabar876531.rzp@rxairtel"))
        assertEquals("District Movies", d("districtmovies.payu@hdfcbank"))
        assertEquals("Google Play", d("playstore1.bd@axisbank"))
        assertEquals("Swiggy", d("upiswiggy@icici"))
        assertEquals("DMart", d("dmartavenuesupermart.27186159@hdfcbank"))
    }

    @Test fun idsThatSayNothingAreKept() {
        assertEquals("pinelabs.10502981@pineaxis", d("pinelabs.10502981@pineaxis"))
        assertEquals("msankitsajwanministriestrust.eazypay@icici", d("msankitsajwanministriestrust.eazypay@icici"))
        assertEquals("q691880205@ybl", d("q691880205@ybl"))
    }

    @Test fun peopleWithBrandLikeLettersAreNotRenamed() {
        assertEquals("Uberoi Rahul", d("uberoi.rahul@okaxis"))
    }

    @Test fun onlyRealCompanyEndingsAreDropped() {
        assertEquals("Airtel Unlimited", PayeeNames.display("AIRTEL UNLIMITED"))
        assertEquals("L&T Finance", PayeeNames.display("L&TFINANCELIMITED"))
    }
}
