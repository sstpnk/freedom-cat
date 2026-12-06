package tech.stpnk.freedomcat.bg

internal class AutoSwitchPolicy {
    var failures = 0
        private set

    fun recordFailure() { failures++ }
    fun recordSuccess() { failures = 0 }
    fun shouldSwitch() = failures >= 3

    companion object {
        fun retryDelayMillis(intervalMinutes: Int) = intervalMinutes.coerceIn(1, 720) * 20_000L
        fun bestCandidate(results: List<Pair<Long, Int>>): Long? =
            results.filter { it.second > 0 }.minByOrNull { it.second }?.first
    }
}
