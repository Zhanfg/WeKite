package com.github.wekite.features.items.system.servers

/**
 * Read-only, in-memory UID counter comparisons. Counters are supplied by the platform;
 * no packet contents, endpoints, credentials or account identifiers are collected.
 */
internal object LocalPrivacyTraffic {
    data class Sample(val elapsedMs: Long, val txBytes: Long, val rxBytes: Long) {
        val supported: Boolean get() = elapsedMs >= 0 && txBytes >= 0 && rxBytes >= 0
    }

    data class Delta(val elapsedMs: Long, val txBytes: Long, val rxBytes: Long)

    fun compare(start: Sample, end: Sample): Delta? {
        if (!start.supported || !end.supported) return null
        if (end.elapsedMs < start.elapsedMs || end.txBytes < start.txBytes || end.rxBytes < start.rxBytes) return null
        return Delta(end.elapsedMs - start.elapsedMs, end.txBytes - start.txBytes, end.rxBytes - start.rxBytes)
    }
}
