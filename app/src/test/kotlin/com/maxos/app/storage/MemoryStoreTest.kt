package com.maxos.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryStoreTest {
    private val disk = HashMap<String, String?>()
    private fun store() = MemoryStore(disk::get, disk::set)

    @Test
    fun instructionsAreSeparateFromNotesAndCanBeRemoved() {
        assertTrue(store().saveInstructions("Use Taglish"))
        assertTrue(store().facts.isEmpty())
        assertFalse(store().saveInstructions("my password is abcdef"))
        assertEquals("Use Taglish", store().instructions)
        assertTrue(store().saveInstructions(""))
        assertEquals("", store().instructions)
    }

    @Test
    fun factsSurviveARestartAndCanBeForgotten() {
        store().remember("The user's name is Ana.")
        store().remember("the user's name is ana.")
        store().remember("Likes window seats.")
        assertEquals(listOf(1, 2), store().facts.map { it.id })
        assertTrue("window seats" in store().notes()!!)
        assertTrue(store().forget(1))
        assertFalse(store().forget(1))
        assertEquals(listOf("Likes window seats."), store().facts.map { it.text })
    }

    @Test
    fun secretsAreNeverWritten() {
        val m = store()
        assertFalse(m.remember("My password is hunter2"))
        assertFalse(m.remember("Card 4111 1111 1111 1111"))
        m.addTurn(true, "the OTP is 99 12")
        m.addTurn(true, "call 0917 555 1234")
        val all = disk.values.joinToString()
        listOf("hunter2", "4111", "99 12", "555").forEach { assertFalse(it, it in all) }
    }

    @Test
    fun accountNumbersAreRefusedButPhoneNumbersAreFine() {
        assertFalse(store().remember("My BDO account is 0012 3456 78"))
        assertTrue(store().remember("Kim's number is 0917 555 1234"))
    }

    @Test
    fun conversationsStayInMemoryOnly() {
        disk["memory_previous"] = "old talk"
        val m = store()
        m.beginSession()
        m.addTurn(true, "Let's plan Cebu")
        m.addTurn(false, "Beach first?")
        assertEquals("User: Let's plan Cebu\nYou: Beach first?", m.currentTalk())
        assertTrue(disk.values.all { it == null })
        assertNull(store().notes())
    }

    @Test
    fun aSessionGetsThe20NewestNotes() {
        val m = store()
        (1..25).forEach { m.remember("Note number $it.") }
        val notes = m.notes()!!
        assertTrue(notes.startsWith("Max notes:"))
        assertFalse("number 5." in notes)
        assertTrue("number 6." in notes && "number 25." in notes)
    }

    @Test
    fun switchedOffMemoryIsNeitherWrittenNorUsed() {
        store().remember("Likes tea.")
        store().enabled = false
        val m = store()
        m.addTurn(true, "hello")
        assertEquals("", m.currentTalk())
        assertNull(store().notes())
        store().forgetEverything()
        assertTrue(store().facts.isEmpty())
    }
}
