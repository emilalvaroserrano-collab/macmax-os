package com.maxos.app.observer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionTest {
    private fun turn(user: String, max: String, vararg tools: ToolEvent) = TurnBundle("c1", user, max, tools.toList())
    private fun kinds(b: TurnBundle) = GapSignals.find(b).map { it.kind }.toSet()

    @Test fun ordinaryTurnsHaveNoSignal() {
        assertTrue(GapSignals.find(turn("open youtube", "Done, YouTube is open.", ToolEvent("open_app", "done", "Opened YouTube"))).isEmpty())
        assertTrue(GapSignals.find(turn("text Kim", "Which Kim, the one from work or your cousin?")).isEmpty())
    }

    @Test fun approvalGatesAndBlocksAreNotGaps() {
        assertTrue(GapSignals.find(turn("pay the bill", "Say yes and tap Approve on the card to pay.", ToolEvent("tap", "needs_confirmation", "Payment held"))).isEmpty())
        assertTrue(GapSignals.find(turn("turn on that other accessibility app", "I can't do that, it's blocked for safety.", ToolEvent("tap", "blocked", "Blocked: enabling another accessibility service"))).map { it.kind }.none { it == Signal.Kind.TOOL_FAILED })
        assertTrue(GapSignals.find(turn("log me in", "Please type your password yourself, I never type it.")).none { it.kind == Signal.Kind.HANDED_TO_USER })
    }

    @Test fun failuresHandoffsAndUnbackedClaimsAreSignals() {
        assertEquals(setOf(Signal.Kind.TOOL_FAILED), kinds(turn("open settings", "Hmm.", ToolEvent("tap", "failed", "Tapped Search, but nothing changed on screen."))))
        assertTrue(Signal.Kind.UNKNOWN_TOOL in kinds(turn("x", "y", ToolEvent("run_shell", "failed", "Unknown tool run_shell"))))
        assertTrue(Signal.Kind.NEEDS_ACCESS in kinds(turn("read my calendar", "y", ToolEvent("calendar", "failed", "Calendar needs access. Turn it on in Settings."))))
        assertTrue(Signal.Kind.HANDED_TO_USER in kinds(turn("turn on wifi", "You'll need to tap the Wi-Fi toggle in Settings.")))
        assertTrue(Signal.Kind.HANDED_TO_USER in kinds(turn("buksan mo yung wifi", "I-tap mo lang yung Wi-Fi sa taas.")))
        assertTrue(Signal.Kind.SAID_CANNOT in kinds(turn("run this on my mac", "I can't reach your Mac from here.")))
        assertTrue(Signal.Kind.UNBACKED_CLAIM in kinds(turn("send it to Kim", "Done, sent!")))
        assertTrue(Signal.Kind.TASK_FAILED in GapSignals.find(TurnBundle("c", "order", "", emptyList(), listOf("Task t2 failed: the Order button never appeared."))).map { it.kind })
    }

    @Test fun redactorRemovesSecrets() {
        val s = Redactor.clean("my password is hunter2 and key AIzaSyA1234567890abcdefghijklmnop, mail me at kim@example.com or call +63 917 555 1234, otp 123456, see https://x.example/p?token=abc")
        assertFalse(s.contains("hunter2"))
        assertFalse(s.contains("AIzaSy"))
        assertFalse(s.contains("kim@example.com"))
        assertFalse(s.contains("917 555"))
        assertFalse(s.contains("123456"))
        assertFalse(s.contains("token=abc"))
        assertTrue(s.contains("https://x.example/p"))
        assertTrue(Redactor.clean("a".repeat(500), 50).length <= 50)
        assertFalse(Redactor.clean("Authorization: Bearer abcdefghijklmnop.qrs").contains("abcdefghijklmnop"))
    }

    @Test fun modelAnswersAreValidatedAndRedacted() {
        val json = """{"gaps":[
          {"capability_key":"Terminal Execution!","title":"MAX cannot run commands on a Mac","category":"missing_tool","priority":"P1","user_request":"install deps, password is hunter2",
           "max_response_summary":"gave commands","missing_capability":"Remote terminal","root_cause":"No terminal tool","root_cause_verified":true,"required_component":"Terminal connector",
           "recommended_solution":"Add one","affected_platform":"macOS"},
          {"title":"no key"},
          {"capability_key":"x1z","title":"Odd","category":"MADE_UP","priority":"P9","root_cause":"null","root_cause_verified":true}
        ]}"""
        val out = ObserverPrompt.parse(json, "c9")!!
        assertEquals(2, out.size)
        val a = out[0]
        assertEquals("terminal-execution", a.capabilityKey)
        assertEquals(GapCategory.MISSING_TOOL, a.category)
        assertEquals(GapPriority.P1, a.priority)
        assertFalse(a.userRequest.contains("hunter2"))
        assertTrue(a.rootCauseVerified)
        assertEquals("c9", a.conversationId)
        val b = out[1]
        assertEquals(GapCategory.OTHER, b.category)
        assertEquals(GapPriority.P2, b.priority)
        assertNull(b.rootCause)
        assertFalse(b.rootCauseVerified)
        assertNull(ObserverPrompt.parse("not json", "c"))
        assertEquals(0, ObserverPrompt.parse("```json\n{\"gaps\":[]}\n```", "c")!!.size)
    }

    @Test fun promptKeepsDataFencedAndRedacted() {
        val p = ObserverPrompt.build(turn("my pin is 4321, open the bank", "ok", ToolEvent("open_app", "failed", "Not installed")), listOf(Signal(Signal.Kind.TOOL_FAILED, "x")), listOf("bank-app"))
        assertTrue(p.contains("<data>") && p.contains("</data>"))
        assertFalse(p.contains("4321"))
        assertTrue(p.contains("Known capability_key values: bank-app"))
    }

    @Test fun localFallbackRecordsOnlyHardEvidenceWithoutInventingCauses() {
        val b = turn("turn on wifi", "You'll need to tap Wi-Fi.", ToolEvent("tap", "failed", "Tapped Wi-Fi, but nothing changed on screen."), ToolEvent("tap", "failed", "Tapped again, nothing changed."))
        val out = ObserverPrompt.fallback(b, GapSignals.find(b))
        assertEquals(1, out.size)
        assertEquals(GapCategory.EXECUTION_FAILURE, out[0].category)
        assertNull(out[0].rootCause)
        assertFalse(out[0].rootCauseVerified)
    }

    @Test fun idsAndKeys() {
        assertEquals("CAP-000042", CapabilityRecord.formatId(42))
        assertEquals(42L, CapabilityRecord.parseId("cap-000042"))
        assertEquals("remote-terminal-execution", CapabilityKeys.normalize("  Remote terminal_execution "))
        assertTrue(CapabilityKeys.similarity("execute terminal commands", "terminal command execution") >= 0.5)
        assertEquals(GapPriority.P0, GapPriority.P0.raised())
        assertTrue(GapStatus.IN_PROGRESS.unresolved)
        assertFalse(GapStatus.VERIFIED.unresolved)
    }
}
