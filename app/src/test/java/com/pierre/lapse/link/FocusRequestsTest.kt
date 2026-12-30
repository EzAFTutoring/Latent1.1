package com.pierre.lapse.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FocusRequestsTest {
    private val note = NoteRef("01k2abcdefghjkmnpqrstvwxyz", title = "Physics")
    private val toggle = StudyLink.ToggleFocus(note)

    private fun decide(link: StudyLink, choice: OtherAppsChoice, fromUnbound: Boolean, phase: RecorderPhase) =
        FocusRequests.decide(link, choice, fromUnbound, phase)

    @Test fun offNeverStartsOrStops() {
        for (phase in listOf(RecorderPhase.IDLE, RecorderPhase.ACTIVE)) {
            for (from in listOf(true, false)) {
                assertTrue(decide(toggle, OtherAppsChoice.OFF, from, phase) is LinkDecision.Ignore)
            }
        }
    }

    @Test fun askAlwaysAsksEvenForUnbound() {
        assertEquals(LinkDecision.Ask(true, note), decide(toggle, OtherAppsChoice.ASK, true, RecorderPhase.IDLE))
        assertEquals(LinkDecision.Ask(false, null), decide(toggle, OtherAppsChoice.ASK, true, RecorderPhase.ACTIVE))
    }

    @Test fun rightAwayOnlyForUnbound() {
        assertEquals(LinkDecision.Start(note), decide(toggle, OtherAppsChoice.UNBOUND_RIGHT_AWAY, true, RecorderPhase.IDLE))
        assertEquals(LinkDecision.Stop, decide(toggle, OtherAppsChoice.UNBOUND_RIGHT_AWAY, true, RecorderPhase.ACTIVE))
        // Any other app still needs a tap.
        assertEquals(LinkDecision.Ask(true, note), decide(toggle, OtherAppsChoice.UNBOUND_RIGHT_AWAY, false, RecorderPhase.IDLE))
        assertEquals(LinkDecision.Ask(false, null), decide(StudyLink.StopFocus, OtherAppsChoice.UNBOUND_RIGHT_AWAY, false, RecorderPhase.ACTIVE))
    }

    @Test fun startAndStopOnlyWhenTheyMakeSense() {
        val choice = OtherAppsChoice.UNBOUND_RIGHT_AWAY
        assertTrue(decide(StudyLink.StartFocus(null), choice, true, RecorderPhase.ACTIVE) is LinkDecision.Ignore)
        assertTrue(decide(StudyLink.StopFocus, choice, true, RecorderPhase.IDLE) is LinkDecision.Ignore)
        assertTrue(decide(toggle, choice, true, RecorderPhase.SAVING) is LinkDecision.Ignore)
        assertEquals(LinkDecision.Start(null), decide(StudyLink.StartFocus(null), choice, true, RecorderPhase.IDLE))
    }

    @Test fun openingASessionNeverInterruptsRecording() {
        val open = StudyLink.OpenSession("abc")
        assertEquals(LinkDecision.OpenSession("abc"), decide(open, OtherAppsChoice.OFF, false, RecorderPhase.IDLE))
        assertTrue(decide(open, OtherAppsChoice.OFF, false, RecorderPhase.ACTIVE) is LinkDecision.Ignore)
        assertTrue(decide(open, OtherAppsChoice.OFF, false, RecorderPhase.SAVING) is LinkDecision.Ignore)
    }

    @Test fun unboundLinksAreNotForLapse() {
        val result = decide(StudyLink.OpenNote(note), OtherAppsChoice.UNBOUND_RIGHT_AWAY, true, RecorderPhase.IDLE)
        assertTrue(result is LinkDecision.Ignore)
    }

    @Test fun aTapIsCheckedAgainstTheSessionAsItIsNow() {
        val askStart = LinkDecision.Ask(true, note)
        assertEquals(LinkDecision.Start(note), FocusRequests.confirmed(askStart, RecorderPhase.IDLE))
        assertTrue(FocusRequests.confirmed(askStart, RecorderPhase.ACTIVE) is LinkDecision.Ignore)
        val askStop = LinkDecision.Ask(false, null)
        assertEquals(LinkDecision.Stop, FocusRequests.confirmed(askStop, RecorderPhase.ACTIVE))
        assertTrue(FocusRequests.confirmed(askStop, RecorderPhase.IDLE) is LinkDecision.Ignore)
        assertTrue(FocusRequests.confirmed(askStop, RecorderPhase.SAVING) is LinkDecision.Ignore)
    }
}
