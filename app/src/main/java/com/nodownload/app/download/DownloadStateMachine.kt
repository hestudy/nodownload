package com.nodownload.app.download

/**
 * Pure, deterministic state transition table for download tasks.
 *
 * Guarantees key safety invariants:
 * 1. COMPLETED is strictly terminal (no event can revert a completed download).
 * 2. PAUSED tasks ignore late in-flight PROGRESS / ENTER_REMUX / FAIL callbacks from cancelled coroutines.
 * 3. Only QUEUED / DOWNLOADING / REMUXING tasks may advance toward COMPLETED.
 * 4. Process death recovery maps any active state cleanly back to PAUSED without losing progress.
 */
enum class DownloadEvent {
    START,
    PROGRESS,
    ENTER_REMUX,
    COMPLETE,
    PAUSE,
    FAIL,
    PROCESS_RESTART
}

object DownloadStateMachine {

    /**
     * Returns the next legal [DownloadStatus], or `null` if the transition is forbidden
     * and must be ignored (e.g., stale worker callback arriving after user paused the task).
     */
    fun transition(current: DownloadStatus, event: DownloadEvent): DownloadStatus? {
        return when (current) {
            DownloadStatus.QUEUED -> when (event) {
                DownloadEvent.START, DownloadEvent.PROGRESS -> DownloadStatus.DOWNLOADING
                DownloadEvent.ENTER_REMUX -> DownloadStatus.REMUXING
                DownloadEvent.COMPLETE -> DownloadStatus.COMPLETED
                DownloadEvent.PAUSE, DownloadEvent.PROCESS_RESTART -> DownloadStatus.PAUSED
                DownloadEvent.FAIL -> DownloadStatus.FAILED
            }

            DownloadStatus.DOWNLOADING -> when (event) {
                DownloadEvent.START, DownloadEvent.PROGRESS -> DownloadStatus.DOWNLOADING
                DownloadEvent.ENTER_REMUX -> DownloadStatus.REMUXING
                DownloadEvent.COMPLETE -> DownloadStatus.COMPLETED
                DownloadEvent.PAUSE, DownloadEvent.PROCESS_RESTART -> DownloadStatus.PAUSED
                DownloadEvent.FAIL -> DownloadStatus.FAILED
            }

            DownloadStatus.REMUXING -> when (event) {
                DownloadEvent.PROGRESS, DownloadEvent.ENTER_REMUX -> DownloadStatus.REMUXING
                DownloadEvent.COMPLETE -> DownloadStatus.COMPLETED
                DownloadEvent.PAUSE, DownloadEvent.PROCESS_RESTART -> DownloadStatus.PAUSED
                DownloadEvent.FAIL -> DownloadStatus.FAILED
                DownloadEvent.START -> null
            }

            DownloadStatus.PAUSED -> when (event) {
                DownloadEvent.START -> DownloadStatus.DOWNLOADING
                DownloadEvent.PAUSE, DownloadEvent.PROCESS_RESTART -> DownloadStatus.PAUSED
                // Stale callbacks from cancelled workers MUST NOT resurrect a paused task
                DownloadEvent.PROGRESS,
                DownloadEvent.ENTER_REMUX,
                DownloadEvent.COMPLETE,
                DownloadEvent.FAIL -> null
            }

            DownloadStatus.FAILED -> when (event) {
                DownloadEvent.START -> DownloadStatus.DOWNLOADING
                DownloadEvent.PROCESS_RESTART -> DownloadStatus.FAILED
                DownloadEvent.PROGRESS,
                DownloadEvent.ENTER_REMUX,
                DownloadEvent.COMPLETE,
                DownloadEvent.PAUSE,
                DownloadEvent.FAIL -> null
            }

            DownloadStatus.COMPLETED -> when (event) {
                DownloadEvent.PROCESS_RESTART -> DownloadStatus.COMPLETED
                // Strictly terminal
                else -> null
            }
        }
    }

    fun isTerminal(status: DownloadStatus): Boolean = status == DownloadStatus.COMPLETED
}
