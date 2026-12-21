package com.maxos.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmationBrokerTest {
    private var now = 1_000L
    private val b = ConfirmationBroker({ now })
    private fun hold(pay: Boolean = false) = b.hold(HeldAction("tap", mapOf("target" to "n1"), "Send?", pay))
    private fun ok(id: String) = b.confirm(id, "yes") is ConfirmResult.Approved

    @Test fun modelClaimAloneIsNotEnough() = assertFalse(ok(hold()))

    @Test fun acceptsEnglishAndFilipinoYes() {
        for (w in listOf("Yes.", "send it", "go ahead", "Oo", "sige na", "tuloy mo")) {
            val id = hold()
            b.noteUserTranscript(w)
            assertTrue(w, ok(id))
            now += 20_000
        }
    }

    @Test fun yesBeforeTheQuestionDoesNotCount() {
        b.noteUserTranscript("yes")
        now += 10
        assertFalse(ok(hold()))
    }

    @Test fun sameTickYesCannotBeReusedForANewQuestion() {
        val id = hold()
        b.noteUserTranscript("yes")
        assertTrue(ok(id))
        assertFalse(ok(hold()))
    }

    @Test fun expiresAtThirtySeconds() {
        val id = hold()
        now += 30_000
        b.noteUserTranscript("yes")
        assertFalse(ok(id))
    }

    @Test fun aCorrectionIsNotApproval() {
        val id = hold()
        b.noteUserTranscript("yes, but send it to someone else")
        assertFalse(ok(id))
    }

    @Test fun refusalWins() {
        val id = hold()
        b.noteUserTranscript("yes... no wait")
        assertFalse(ok(id))
        assertFalse(b.hasPending())
    }

    @Test fun oldYesAndExpiredHoldFail() {
        val id = hold()
        b.noteUserTranscript("yes")
        now += 15_001
        assertFalse(ok(id))
        now += 15_000
        b.noteUserTranscript("yes")
        assertFalse(ok(id))
    }

    @Test fun worksOnlyOnce() {
        val id = hold()
        b.noteUserTranscript("yes")
        assertTrue(ok(id))
        assertFalse(ok(id))
    }

    @Test fun paymentNeedsBothVoiceAndTap() {
        val voiceOnly = hold(pay = true)
        b.noteUserTranscript("yes")
        assertFalse(ok(voiceOnly))
        b.approveTapped(voiceOnly)
        assertTrue(ok(voiceOnly))
        now += 20_000
        val tapOnly = hold(pay = true)
        b.approveTapped(tapOnly)
        assertFalse(ok(tapOnly))
    }

    @Test fun recognisesWhatTheUserSaid() {
        b.noteUserTranscript("my code is 4 8 2 1")
        assertTrue(b.userSaid("4821"))
        assertFalse(b.userSaid("9999"))
        assertEquals(false, b.userSaid(" "))
    }
}
