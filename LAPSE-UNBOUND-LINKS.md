# Links between Lapse and Unbound (version 1)

Both apps use the same link format. The code is `StudyLinks.kt`, kept word for word the same in
both repos (only the package line differs), with the same tests (`StudyLinksTest.kt`). Change both
copies together, or a link from one app stops working in the other.

| Link | Opens in | What it does |
|---|---|---|
| `lapse://session/<sessionId>` | Lapse | Opens that session's page |
| `lapse://focus/start?<note>` | Lapse | Starts a focus session for a note |
| `lapse://focus/stop` | Lapse | Stops and saves the running session |
| `lapse://focus/toggle?<note>` | Lapse | Starts if nothing runs, otherwise stops and saves. The S Pen action uses this |
| `unbound://note/<notebookId>` | Unbound | Opens a note where it was last left |
| `unbound://note/<notebookId>?x=..&y=..&zoom=..` | Unbound | Opens a note at a spot (zoom 1 is 100%) |

`<note>` is optional: `note=<notebookId>&x=..&y=..&zoom=..&title=<title>`.

- x, y and zoom come all three or not at all. Numbers are page units (1/72 inch), as in Unbound.
- The title is percent-encoded UTF-8, at most 200 characters, and only travels inside focus links,
  so Lapse can show it. A note link never carries a title.
- IDs are 1 to 64 letters, digits, `-` or `_`. Lapse uses UUIDs, Unbound its 26-character IDs.
- A link longer than 2048 characters, a repeated or unknown key, or a broken `%` is refused whole.

## Packages

- Lapse: `com.pierre.lapse`. Links arrive at `.link.LinkActivity`.
- Unbound: `com.pierre.noteapp`. Links arrive at `.MainActivity`.

## Who may start the camera

A link never makes Lapse record by itself. Lapse decides in `FocusRequests.kt`:

- **Off:** links can open a session page, but never start or stop one.
- **Ask me each time** (the default): Lapse comes to the front and asks before it starts or stops.
- **Right away, but only from Unbound:** Lapse skips the question only when Android names Unbound
  as the sender (Unbound opens the link "for a result", so Android fills that in and no app can fake
  it) and Unbound's signing key matches `signing/fingerprint.txt` in the Unbound repo. Any other
  app still gets the question.

Recording always happens with Lapse on screen and its camera preview showing. Android does not let
an app in the background open another app's screen, and Lapse still pauses when it is no longer
visible, as before.

## Ideas for later

- Study time per note: Lapse already saves which note each session was for (`unbound_links.json`).
- A shared Kotlin module so `StudyLinks.kt` exists once.
