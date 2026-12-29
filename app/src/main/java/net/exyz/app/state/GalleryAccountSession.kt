package net.exyz.app.state

import kotlinx.coroutines.flow.MutableStateFlow
import net.exyz.app.data.AccountIdentity
import net.exyz.app.data.Credentials
import net.exyz.app.model.IdentityMode
import net.exyz.app.model.Site
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** A local sign-in is active before its remote preferences are fetched. */
internal class GalleryAccountSession {
    val credentials = AtomicReference(Credentials.ANONYMOUS)
    val epoch = AtomicLong(0)
    val account = MutableStateFlow(AccountUiState())

    fun switchAccount(
        auth: Credentials,
        preferences: PreferenceController,
        requireFresh: Boolean = false,
        reset: () -> Unit,
    ) {
        credentials.set(auth)
        epoch.incrementAndGet()
        account.value = AccountUiState(username = auth.username, signedIn = auth.isSignedIn)
        reset()
        preferences.switchAccount(requireFresh = requireFresh)
    }
}

internal fun Site.verifiedCredentials(username: String, key: String, identity: AccountIdentity): Credentials =
    when (identityPolicy.identityMode) {
        IdentityMode.CLIENT_USERNAME -> Credentials(username, key)
        IdentityMode.SERVER_CANONICAL_WITH_ID -> Credentials(
            identity.name.ifBlank { username },
            key,
            identity.id.takeIf { it > 0L }?.toString(),
        )
    }
