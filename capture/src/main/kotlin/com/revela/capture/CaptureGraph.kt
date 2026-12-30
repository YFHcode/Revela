package com.revela.capture

/**
 * Dependencies the capture workers need at runtime. The Application class
 * implements [CaptureGraphOwner]; workers reach it through their
 * applicationContext (manual DI, no framework).
 */
class CaptureGraph(
    val usageStatsCollector: UsageStatsCollector,
    /** Runs after each background capture, while the last minutes are fresh. */
    val afterCapture: suspend () -> Unit = {},
)

interface CaptureGraphOwner {
    val captureGraph: CaptureGraph
}
