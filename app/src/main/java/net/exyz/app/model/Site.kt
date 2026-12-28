package net.exyz.app.model

/** Stable site identity for persisted records and the native bridge. */
enum class Site(
    val id: String,
    val title: String,
    val origin: String,
    val revision: String,
    val capabilities: SiteCapabilities,
    val searchDialect: SearchDialect,
    val identityPolicy: IdentityPolicy,
    val routes: SiteRoutes = SiteRoutes(),
) {
    E621(
        id = "e621",
        title = "e621",
        origin = "https://e621.net",
        revision = "2026-11-02",
        capabilities = SiteCapabilities(avatars = true, userProfiles = true, publicFavorites = true, postVoting = true, commentVoting = true, commentHiding = true, commentEditing = true),
        searchDialect = E621_SEARCH_DIALECT,
        identityPolicy = IdentityPolicy(IdentityMode.CLIENT_USERNAME, FavoriteOwnerSyntax.USERNAME),
    ),
    BLEP(
        id = "blep",
        title = "Blep",
        origin = "https://blep.art",
        revision = "2026-11-04",
        capabilities = SiteCapabilities(avatars = false, userProfiles = true, publicFavorites = true, postVoting = true, commentVoting = true, commentHiding = true, commentEditing = true),
        searchDialect = BLEP_SEARCH_DIALECT,
        identityPolicy = IdentityPolicy(
            IdentityMode.SERVER_CANONICAL_WITH_ID,
            FavoriteOwnerSyntax.BANG_ACCOUNT_ID_OR_USERNAME,
        ),
    ),
    FLOOFGENS(
        id = "floofgens",
        title = "Floofgens",
        origin = "https://floofgens.net",
        revision = "2026-11-20",
        capabilities = SiteCapabilities(avatars = false, remotePreferences = true, userProfiles = true, publicFavorites = true, postVoting = true, commentVoting = true, commentHiding = true, commentEditing = true),
        searchDialect = FLOOFGENS_SEARCH_DIALECT,
        identityPolicy = IdentityPolicy(
            IdentityMode.SERVER_CANONICAL_WITH_ID,
            FavoriteOwnerSyntax.BANG_ACCOUNT_ID_OR_USERNAME,
        ),
    );

    val host: String get() = origin.removePrefix("https://")
    val apiKeyHelp: String get() = routes.apiKeyHelpUrl(origin)
    val termsUrl: String get() = routes.termsUrl(origin)
    val privacyUrl: String get() = routes.privacyUrl(origin)
    fun postUrl(id: Long): String = routes.postUrl(origin, id)

    companion object {
        val DEFAULT: Site = E621

        fun fromId(id: String): Site? = entries.firstOrNull { it.id == id }
    }
}

data class SiteRoutes(
    val apiKeyHelpPath: String = "/help/api#basics",
    val termsPath: String = "/terms_of_use",
    val privacyPath: String = "/static/privacy",
    val postPathTemplate: String = "/posts/{id}",
) {
    fun apiKeyHelpUrl(origin: String): String = origin + apiKeyHelpPath
    fun termsUrl(origin: String): String = origin + termsPath
    fun privacyUrl(origin: String): String = origin + privacyPath
    fun postUrl(origin: String, id: Long): String = origin + postPathTemplate.replace("{id}", id.toString())
}

enum class IdentityMode { CLIENT_USERNAME, SERVER_CANONICAL_WITH_ID }

enum class FavoriteOwnerSyntax { USERNAME, BANG_ACCOUNT_ID_OR_USERNAME }

data class IdentityPolicy(
    val identityMode: IdentityMode,
    val favoriteOwnerSyntax: FavoriteOwnerSyntax,
) {
    fun favoriteOwnerToken(username: String, accountId: String?): String = when (favoriteOwnerSyntax) {
        FavoriteOwnerSyntax.USERNAME -> username
        FavoriteOwnerSyntax.BANG_ACCOUNT_ID_OR_USERNAME -> accountId?.let { "!$it" } ?: username
    }
}

data class SiteCapabilities(
    val avatars: Boolean,
    val remotePreferences: Boolean = true,
    val userProfiles: Boolean = false,
    val publicFavorites: Boolean = false,
    val postVoting: Boolean = false,
    val commentVoting: Boolean = false,
    val commentEditing: Boolean = false,
    val commentHiding: Boolean = false,
)
