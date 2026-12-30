package com.pierre.lapse.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The same examples are in both apps, so a change that breaks the other app fails here first. */
class StudyLinksTest {
    private val noteId = "01k2abcdefghjkmnpqrstvwxyz"
    private val sessionId = "3f2b8c1e-5d4a-4f8e-9b7c-1a2b3c4d5e6f"

    @Test fun sessionLinkGoesBothWays() {
        val link = StudyLinks.session(sessionId)
        assertEquals("lapse://session/$sessionId", link)
        assertEquals(StudyLink.OpenSession(sessionId), StudyLinks.parse(link))
    }

    @Test fun startWithoutANote() {
        assertEquals("lapse://focus/start", StudyLinks.start())
        assertEquals(StudyLink.StartFocus(null), StudyLinks.parse("lapse://focus/start"))
    }

    @Test fun toggleCarriesTheNoteSpotAndTitle() {
        val note = NoteRef(noteId, x = 120.5, y = -40.0, zoom = 2.0, title = "Physics: Ch. 4 & 5 (é)")
        val link = StudyLinks.toggle(note)
        assertEquals("lapse://focus/toggle?note=$noteId&x=120.5&y=-40&zoom=2&title=Physics%3A%20Ch.%204%20%26%205%20%28%C3%A9%29", link)
        assertEquals(StudyLink.ToggleFocus(note), StudyLinks.parse(link))
    }

    @Test fun stopHasNothingElse() {
        assertEquals(StudyLink.StopFocus, StudyLinks.parse("lapse://focus/stop"))
        assertNull(StudyLinks.parse("lapse://focus/stop?note=$noteId"))
    }

    @Test fun noteLinksMatchTheNoteLinksPrototype() {
        assertEquals("unbound://note/$noteId", StudyLinks.note(NoteRef(noteId)))
        assertEquals(StudyLink.OpenNote(NoteRef(noteId)), StudyLinks.parse("unbound://note/$noteId"))
        val spot = NoteRef(noteId, 10.0, 20.25, 1.5)
        assertEquals("unbound://note/$noteId?x=10&y=20.25&zoom=1.5", StudyLinks.note(spot))
        assertEquals(StudyLink.OpenNote(spot), StudyLinks.parse(StudyLinks.note(spot)))
    }

    @Test fun aNoteLinkNeverCarriesATitle() {
        assertEquals("unbound://note/$noteId", StudyLinks.note(NoteRef(noteId, title = "Secret")))
        assertNull(StudyLinks.parse("unbound://note/$noteId?title=x"))
    }

    @Test fun schemeAndHostIgnoreCase() {
        assertEquals(StudyLink.StopFocus, StudyLinks.parse("LAPSE://Focus/STOP"))
    }

    @Test fun refusesAnythingElse() {
        val bad = listOf(
            "", "lapse:", "lapse://", "lapse://session/", "lapse://session/a/b", "lapse://session/../x",
            "lapse://session/a b", "lapse://session/$sessionId?x=1", "lapse://focus/record", "lapse://camera/on",
            "http://session/$sessionId", "unbound://note/", "unbound://folder/$noteId",
            "lapse://focus/start?note=../x", "lapse://focus/start?x=1&y=2&zoom=3",
            "lapse://focus/start?note=$noteId&x=1&y=2", "lapse://focus/start?note=$noteId&x=1&y=2&zoom=0",
            "lapse://focus/start?note=$noteId&x=NaN&y=2&zoom=1", "lapse://focus/start?note=$noteId&x=Infinity&y=2&zoom=1",
            "lapse://focus/start?note=$noteId&note=$noteId", "lapse://focus/start?note=$noteId&extra=1",
            "lapse://focus/start?note=$noteId&title=%E", "lapse://focus/start?note=$noteId&title=%ZZ",
            "lapse://focus/start?note=$noteId&title=%FF", "lapse://focus/start?note=$noteId&title=%20",
            "lapse://session/" + "a".repeat(65),
            "lapse://focus/start?note=$noteId&title=" + "a".repeat(StudyLinks.MAX_LENGTH),
        )
        for (text in bad) assertNull(StudyLinks.parse(text), "should refuse: $text")
    }

    @Test fun titlesAreCleanedAndShortened() {
        val long = "x".repeat(300)
        val parsed = StudyLinks.parse(StudyLinks.start(NoteRef(noteId, title = "a\nb\t$long"))) as StudyLink.StartFocus
        val title = parsed.note!!.title!!
        assertTrue(title.startsWith("a b x"))
        assertEquals(StudyLinks.MAX_TITLE_LENGTH, title.length)
    }

    @Test fun aFragmentIsIgnored() {
        assertEquals(StudyLink.OpenSession(sessionId), StudyLinks.parse("lapse://session/$sessionId#top"))
    }

    @Test fun writingRefusesBadInput() {
        assertFailsWith<IllegalArgumentException> { StudyLinks.session("a/b") }
        assertFailsWith<IllegalArgumentException> { StudyLinks.note(NoteRef(noteId, x = 1.0)) }
        assertFailsWith<IllegalArgumentException> { StudyLinks.toggle(NoteRef(noteId, 1.0, 1.0, -1.0)) }
    }

    @Test fun everyLinkReadsBackTheSame() {
        val links = listOf(
            StudyLink.OpenSession(sessionId), StudyLink.StartFocus(null), StudyLink.StopFocus,
            StudyLink.ToggleFocus(NoteRef(noteId, title = "Calc")), StudyLink.StartFocus(NoteRef(noteId, 0.0, 0.0, 6.0)),
            StudyLink.OpenNote(NoteRef(noteId, 1e20, -3.75, 0.25)),
        )
        for (link in links) assertEquals(link, StudyLinks.parse(StudyLinks.format(link)))
    }
}
