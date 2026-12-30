package com.pierre.lapse.remote

import kotlin.test.Test
import kotlin.test.assertTrue

/** With Connect to Unbound off, the link code is never reached: nothing listens and nothing is asked. */
class OrdinarySessionTest {
    @Test fun nothingRunsUntilConnectIsTurnedOn() {
        // The server only exists once RemoteLink.turnOn is called (see RemoteLink.kt). Building one
        // here opens no socket by itself and starts no thread until asked.
        val threadsBefore = Thread.activeCount()
        LinkServer(FakeRecorder(java.nio.file.Files.createTempDirectory("x").toFile()), MemoryTablets(), { _, _ -> false })
        assertTrue(Thread.activeCount() <= threadsBefore)
    }
}
