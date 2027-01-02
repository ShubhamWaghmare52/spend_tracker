package com.shubham.spendtracker.parser

import org.junit.Assert.assertEquals
import org.junit.Test

class HandleNamesTest {
    @Test fun personalIdJoinsTheNamedPersonWhenTheNameIsUnambiguous() {
        val names = listOf("Pranav Amar Bhosale", "PRANAV AMAR BHOSALE", "Rahul Sharma", "Pranav Joshi")
        assertEquals("Pranav Amar Bhosale", HandleNames.nameFor("pranavbhosale2001@oksbi", names))
        assertEquals("Rahul Sharma", HandleNames.nameFor("sharma.rahul-2@okaxis", names))
        // Two different people could spell it, or the ID is too short or masked: no guess.
        assertEquals(null, HandleNames.nameFor("pranavbhosale@oksbi", names + "Pranav K Bhosale"))
        assertEquals(null, HandleNames.nameFor("rs@okaxis", names))
        assertEquals(null, HandleNames.nameFor("*vi77@okaxis", names))
    }
}
