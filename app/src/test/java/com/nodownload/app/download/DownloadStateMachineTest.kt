package com.nodownload.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DownloadStateMachineTest {

    @Test
    fun exhaustiveTransitionMatrixSatisfiesAllSafetyInvariants() {
        for (status in DownloadStatus.entries) {
            for (event in DownloadEvent.entries) {
                val next = DownloadStateMachine.transition(status, event)

                // Invariant 1: COMPLETED is strictly terminal (only PROCESS_RESTART preserves it)
                if (status == DownloadStatus.COMPLETED) {
                    if (event == DownloadEvent.PROCESS_RESTART) {
                        assertEquals(DownloadStatus.COMPLETED, next)
                    } else {
                        assertNull("COMPLETED must reject $event", next)
                    }
                }

                // Invariant 2: PAUSED must reject all stale worker callbacks
                if (status == DownloadStatus.PAUSED && event in setOf(
                        DownloadEvent.PROGRESS,
                        DownloadEvent.ENTER_REMUX,
                        DownloadEvent.COMPLETE,
                        DownloadEvent.FAIL
                    )
                ) {
                    assertNull("PAUSED must reject stale worker event $event", next)
                }

                // Invariant 3: PROCESS_RESTART never leaves any task in an active running state
                if (event == DownloadEvent.PROCESS_RESTART) {
                    assertNotNull(next)
                    assertTrue(
                        "PROCESS_RESTART must never produce active state, got $next from $status",
                        next !in setOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.REMUXING)
                    )
                }

                // Invariant 4: FAILED can only recover via explicit user START
                if (status == DownloadStatus.FAILED && event != DownloadEvent.START && event != DownloadEvent.PROCESS_RESTART) {
                    assertNull("FAILED must reject $event", next)
                }
            }
        }
    }

    @Test
    fun randomized1000StepEventInterleavingNeverViolatesInvariants() {
        val rng = Random(20261222L)
        val events = DownloadEvent.entries

        repeat(50) {
            var state = DownloadStatus.QUEUED
            var reachedCompleted = false

            repeat(20) {
                val event = events[rng.nextInt(events.size)]
                val next = DownloadStateMachine.transition(state, event)
                if (next != null) {
                    // Once completed, state can never leave COMPLETED
                    if (reachedCompleted) {
                        assertEquals(DownloadStatus.COMPLETED, next)
                    }
                    // PAUSED cannot jump straight to COMPLETED or REMUXING without START
                    if (state == DownloadStatus.PAUSED) {
                        assertTrue(next == DownloadStatus.PAUSED || next == DownloadStatus.DOWNLOADING)
                    }
                    state = next
                    if (state == DownloadStatus.COMPLETED) {
                        reachedCompleted = true
                    }
                }
            }
        }
    }
}
