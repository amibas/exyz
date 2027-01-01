package net.exyz.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRecoveryTrackerTest {
    @Test
    fun onlineColdStartAndRepeatedCapabilitiesDoNotEmitSpuriousRecovery() {
        val tracker = NetworkRecoveryTracker(initialNetwork = "wifi", initialUsable = true)

        tracker.onAvailable("wifi")
        assertFalse(tracker.onCapabilitiesChanged("wifi", hasInternet = true, isValidated = true))
        assertFalse(tracker.onCapabilitiesChanged("wifi", hasInternet = true, isValidated = true))
    }

    @Test
    fun offlineOrUnvalidatedStartEmitsOnceWhenInternetValidates() {
        val tracker = NetworkRecoveryTracker(initialNetwork = null, initialUsable = false)

        tracker.onAvailable("wifi")
        assertFalse(tracker.onCapabilitiesChanged("wifi", hasInternet = true, isValidated = false))
        assertTrue(tracker.onCapabilitiesChanged("wifi", hasInternet = true, isValidated = true))
        assertFalse(tracker.onCapabilitiesChanged("wifi", hasInternet = true, isValidated = true))
    }

    @Test
    fun lossAndReconnectEmitRecoveryWhileStaleLostIsIgnored() {
        val tracker = NetworkRecoveryTracker(initialNetwork = "wifi", initialUsable = true)

        // Switching to cellular before wifi's onLost arrives emits recovery once and ignores stale onLost("wifi").
        tracker.onAvailable("cell")
        assertTrue(tracker.onCapabilitiesChanged("cell", hasInternet = true, isValidated = true))
        tracker.onLost("wifi")
        assertFalse(tracker.onCapabilitiesChanged("cell", hasInternet = true, isValidated = true))

        // Losing the active network then regaining validated internet emits recovery again.
        tracker.onLost("cell")
        assertFalse(tracker.onCapabilitiesChanged("wifi", hasInternet = false, isValidated = true))
        assertTrue(tracker.onCapabilitiesChanged("wifi", hasInternet = true, isValidated = true))
    }
}
