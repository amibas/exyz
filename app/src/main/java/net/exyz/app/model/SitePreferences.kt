package net.exyz.app.model

internal data class SitePreferences(
    val id: Long = 0,
    val name: String = "",
    val avatar: Long? = null,
    val about: String = "",
    val artInfo: String = "",
    val blocked: String = "",
    val blockAuthors: Boolean = false,
    val safe: Boolean = false,
    val threshold: Int = -10000,
    val hideComments: Boolean = false,
    val collapseDescription: Boolean = false,
    val showStats: Boolean = true,
)
