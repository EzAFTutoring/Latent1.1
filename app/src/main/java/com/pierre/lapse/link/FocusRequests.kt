package com.pierre.lapse.link

/** Whether other apps may start and stop sessions. Lapse asks each time until you choose otherwise. */
enum class OtherAppsChoice(val label: String) {
    OFF("Off"),
    ASK("Ask me each time"),
    UNBOUND_RIGHT_AWAY("Right away, but only from Unbound"),
}

enum class RecorderPhase { IDLE, ACTIVE, SAVING }

/** What Lapse does with a link. Decided here, in plain Kotlin, so it can be tested without a phone. */
sealed interface LinkDecision {
    data class Start(val note: NoteRef?) : LinkDecision
    data object Stop : LinkDecision
    data class OpenSession(val sessionId: String) : LinkDecision
    /** Show "Start a session for …?" or "Stop and save?" and wait for a tap. */
    data class Ask(val start: Boolean, val note: NoteRef?) : LinkDecision
    data class Ignore(val message: String) : LinkDecision
}

object FocusRequests {
    /**
     * @param fromUnbound true only when Android named Unbound as the app that sent the link and its
     *   signing key matches Unbound's. A link from anywhere else is never acted on without a tap.
     */
    fun decide(link: StudyLink, choice: OtherAppsChoice, fromUnbound: Boolean, phase: RecorderPhase): LinkDecision {
        if (link is StudyLink.OpenSession) {
            return if (phase == RecorderPhase.IDLE) LinkDecision.OpenSession(link.sessionId)
            else LinkDecision.Ignore("Finish this session first, then open the link again")
        }
        val start = when (link) {
            is StudyLink.StartFocus -> true
            StudyLink.StopFocus -> false
            is StudyLink.ToggleFocus -> phase == RecorderPhase.IDLE
            else -> return LinkDecision.Ignore("That link is for Unbound, not Lapse")
        }
        val note = when {
            !start -> null
            link is StudyLink.StartFocus -> link.note
            link is StudyLink.ToggleFocus -> link.note
            else -> null
        }
        when {
            phase == RecorderPhase.SAVING -> return LinkDecision.Ignore("Still saving the last session")
            start && phase == RecorderPhase.ACTIVE -> return LinkDecision.Ignore("A session is already running")
            !start && phase == RecorderPhase.IDLE -> return LinkDecision.Ignore("No session is running")
        }
        return when (choice) {
            OtherAppsChoice.OFF -> LinkDecision.Ignore("Starting sessions from other apps is off in Lapse's settings")
            OtherAppsChoice.ASK -> LinkDecision.Ask(start, note)
            OtherAppsChoice.UNBOUND_RIGHT_AWAY ->
                if (!fromUnbound) LinkDecision.Ask(start, note)
                else if (start) LinkDecision.Start(note) else LinkDecision.Stop
        }
    }

    /** After a tap on the question. The session may have changed while it was showing. */
    fun confirmed(ask: LinkDecision.Ask, phase: RecorderPhase): LinkDecision = when {
        phase == RecorderPhase.SAVING -> LinkDecision.Ignore("Still saving the last session")
        ask.start && phase == RecorderPhase.IDLE -> LinkDecision.Start(ask.note)
        !ask.start && phase == RecorderPhase.ACTIVE -> LinkDecision.Stop
        ask.start -> LinkDecision.Ignore("A session is already running")
        else -> LinkDecision.Ignore("No session is running")
    }

    /** A link handed over this long ago is dropped, so an old one can never start a session later. */
    const val MAX_AGE_MS = 30_000L
}
