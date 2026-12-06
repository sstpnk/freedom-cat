package tech.stpnk.freedomcat.bg

import android.content.Context
import android.net.NetworkCapabilities
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import tech.stpnk.freedomcat.FreedomCatApp
import tech.stpnk.freedomcat.R
import tech.stpnk.freedomcat.bg.proto.UrlTest
import tech.stpnk.freedomcat.database.AppDatabase
import tech.stpnk.freedomcat.database.DataStore
import tech.stpnk.freedomcat.database.ProfileManager
import tech.stpnk.freedomcat.ktx.onMainDispatcher

class AutoSwitchMonitor(private val service: BaseService.Interface) {
    private fun networkAvailable(): Boolean {
        val network = FreedomCatApp.underlyingNetwork ?: return false
        val capabilities = FreedomCatApp.connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private suspend fun waitForNextCheck(retry: Boolean): Boolean {
        val interval = DataStore.autoSwitchInterval.coerceIn(1, 720)
        var remaining = if (retry) 60_000L else interval * 60_000L
        while (remaining > 0) {
            val step = minOf(remaining, 60_000L)
            delay(step)
            remaining -= step
            if (!DataStore.autoSwitchEnabled || DataStore.autoSwitchInterval.coerceIn(1, 720) != interval) return false
        }
        return true
    }

    suspend fun run() {
        var retryUnavailable = false
        var retryProfile = 0L
        while (true) {
            if (retryUnavailable && DataStore.selectedProxy != retryProfile) retryUnavailable = false
            if (!DataStore.autoSwitchEnabled) {
                retryUnavailable = false
                delay(5_000L)
                continue
            }
            if (!waitForNextCheck(retryUnavailable)) continue
            if (retryUnavailable && DataStore.selectedProxy != retryProfile) {
                retryUnavailable = false
                continue
            }
            if (!DataStore.autoSwitchEnabled || !networkAvailable()) continue
            val current = DataStore.selectedProxy
            if (current <= 0 || current != DataStore.currentProfile) continue
            val policy = AutoSwitchPolicy()
            for (attempt in 0 until if (retryUnavailable) 1 else 3) {
                if (attempt > 0) delay(AutoSwitchPolicy.retryDelayMillis(DataStore.autoSwitchInterval))
                if (!DataStore.autoSwitchEnabled || !networkAvailable() ||
                    service.data.state != BaseService.State.Connected || DataStore.selectedProxy != current
                ) break
                try {
                    service.data.binder.urlTest()
                    policy.recordSuccess()
                    retryUnavailable = false
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (networkAvailable()) policy.recordFailure()
                }
            }
            if ((!policy.shouldSwitch() && !(retryUnavailable && policy.failures > 0)) || !networkAvailable()) continue
            val ids = DataStore.autoSwitchProfiles.split(',').mapNotNull { it.toLongOrNull() }
                .filter { it != current }.distinct()
            val profiles = if (ids.isEmpty()) emptyList() else AppDatabase.proxyDao.getEntities(ids)
            val results = mutableListOf<Pair<Long, Int>>()
            for (profile in profiles) {
                currentCoroutineContext().ensureActive()
                if (!DataStore.autoSwitchEnabled || !networkAvailable() || DataStore.selectedProxy != current) break
                try {
                    val result = UrlTest().doTest(profile)
                    results.add(profile.id to result)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            currentCoroutineContext().ensureActive()
            if (!DataStore.autoSwitchEnabled || !networkAvailable() || DataStore.selectedProxy != current) continue
            val bestId = AutoSwitchPolicy.bestCandidate(results)
            if (bestId == null) {
                retryUnavailable = true
                retryProfile = current
                val context = service as Context
                try {
                    NotificationManagerCompat.from(context).notify(2031,
                        NotificationCompat.Builder(context, "connection-test")
                            .setSmallIcon(R.drawable.ic_baseline_speed_24)
                            .setContentTitle(context.getString(R.string.auto_switch))
                            .setContentText(context.getString(R.string.auto_switch_unavailable))
                            .setAutoCancel(true).build())
                } catch (_: SecurityException) { }
                continue
            }
            retryUnavailable = false
            val replacement = bestId
            onMainDispatcher {
                if (DataStore.autoSwitchEnabled && networkAvailable() &&
                    service.data.state == BaseService.State.Connected && DataStore.selectedProxy == current &&
                    DataStore.autoSwitchProfiles.split(',').contains(replacement.toString()) &&
                    AppDatabase.proxyDao.getById(replacement) != null
                ) {
                    DataStore.selectedProxy = replacement
                    ProfileManager.postUpdate(current, true)
                    ProfileManager.postUpdate(replacement, true)
                    service.reload()
                }
            }
        }
    }
}
