package net.exyz.app

internal object Native {
    init { System.loadLibrary("exyz_bridge") }

    @Throws(java.io.IOException::class)
    external fun request(action: String, arg: String, page: Int, username: String, key: String, limit: Int = 0): String
}
