package net.exyz.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import net.exyz.app.model.Site
import net.exyz.app.data.NetworkRecoveryMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SiteSessionHostTest {
    private class FakeSession(val site: Site) {
        var released = false
    }

    private class FakeViewModel : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    @Test
    fun reusesSessionAndViewModelStoreOwnerForSameSite() {
        val released = mutableListOf<Site>()
        val host = SiteSessionHost(
            createSession = ::FakeSession,
            releaseSession = {
                it.released = true
                released += it.site
            },
        )

        val first = host.sessionFor(Site.E621)
        val firstOwner = host.viewModelStoreOwnerFor(Site.E621)
        val second = host.sessionFor(Site.E621)
        val secondOwner = host.viewModelStoreOwnerFor(Site.E621)

        assertSame(first, second)
        assertSame(firstOwner, secondOwner)
        assertEquals(Site.E621, host.currentSite())
        assertEquals(emptyList<Site>(), released)
    }

    @Test
    fun switchingSitesReleasesPreviousSessionAndClearsViewModelStore() {
        val released = mutableListOf<FakeSession>()
        val host = SiteSessionHost(
            createSession = ::FakeSession,
            releaseSession = {
                it.released = true
                released += it
            },
        )

        val firstSession = host.sessionFor(Site.E621)
        val firstOwner = host.viewModelStoreOwnerFor(Site.E621)
        val firstVm = ViewModelProvider.create(
            firstOwner.viewModelStore,
            viewModelFactory { initializer { FakeViewModel() } },
        )[FakeViewModel::class]

        val nextSite = Site.entries.first { it != Site.E621 }
        val secondSession = host.sessionFor(nextSite)
        val secondOwner = host.viewModelStoreOwnerFor(nextSite)

        assertNotSame(firstSession, secondSession)
        assertNotEquals(firstOwner, secondOwner)
        assertEquals(listOf(firstSession), released)
        assertEquals(true, firstSession.released)
        assertEquals(true, firstVm.cleared)
        assertEquals(false, secondSession.released)
        assertEquals(nextSite, host.currentSite())
    }

    @Test
    fun clearReleasesActiveSessionAndResetsCurrentSite() {
        val released = mutableListOf<FakeSession>()
        val host = SiteSessionHost(
            createSession = ::FakeSession,
            releaseSession = {
                it.released = true
                released += it
            },
        )

        val session = host.sessionFor(Site.E621)
        val owner = host.viewModelStoreOwnerFor(Site.E621)
        val vm = ViewModelProvider.create(
            owner.viewModelStore,
            viewModelFactory { initializer { FakeViewModel() } },
        )[FakeViewModel::class]

        host.clear()

        assertNull(host.currentSite())
        assertEquals(listOf(session), released)
        assertEquals(true, session.released)
        assertEquals(true, vm.cleared)
    }

    @Test
    fun networkRecoveryRoutesOnlyToActiveSessionAndStopsAfterClear() {
        var emit: (() -> Unit)? = null
        var stopped = 0
        val monitor = object : NetworkRecoveryMonitor {
            override fun start(onRecovered: () -> Unit): () -> Unit {
                emit = onRecovered
                return { stopped++ }
            }
        }
        val recovered = mutableListOf<Site>()
        val host = SiteSessionHost(
            createSession = ::FakeSession,
            releaseSession = { it.released = true },
            networkRecoveryMonitor = monitor,
            onNetworkRecovered = { recovered += it.site },
        )

        val trigger = checkNotNull(emit)
        trigger()
        assertEquals(emptyList<Site>(), recovered)

        host.sessionFor(Site.E621)
        trigger()
        assertEquals(listOf(Site.E621), recovered)

        val nextSite = Site.entries.first { it != Site.E621 }
        host.sessionFor(nextSite)
        trigger()
        assertEquals(listOf(Site.E621, nextSite), recovered)

        host.clear()
        trigger()
        assertEquals(listOf(Site.E621, nextSite), recovered)
        assertEquals(0, stopped)

        val store = androidx.lifecycle.ViewModelStore()
        ViewModelProvider.create(store, viewModelFactory { initializer { host } })[SiteSessionHost::class]
        store.clear()
        assertEquals(1, stopped)
    }
}
