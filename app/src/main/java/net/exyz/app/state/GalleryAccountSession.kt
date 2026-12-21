package net.exyz.app.state

import kotlinx.coroutines.flow.MutableStateFlow
import net.exyz.app.data.Credentials
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** A local sign-in is active before its remote preferences are fetched. */
internal class GalleryAccountSession {
    val credentials = AtomicReference(Credentials.ANONYMOUS)
    val epoch = AtomicLong(0)
    val account = MutableStateFlow(AccountUiState())

    fun switchAccount(auth: Credentials, preferences: PreferenceController, reset: () -> Unit) {
        credentials.set(auth)
        epoch.incrementAndGet()
        account.value = AccountUiState(username = auth.username, signedIn = auth.isSignedIn)
        reset()
        preferences.switchAccount()
    }
}
