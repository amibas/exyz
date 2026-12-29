package net.exyz.app.model

enum class VoteDirection(val value: Int?) {
    Unknown(null), None(0), Up(1), Down(-1);

    companion object {
        fun from(value: Int?): VoteDirection = when (value) {
            1 -> Up
            -1 -> Down
            0 -> None
            else -> Unknown
        }
    }
}

/** Only authenticated reads and confirmed writes can establish the current direction. */
internal data class Vote(val score: Int, val direction: VoteDirection) {
    fun tap(button: VoteDirection): Vote? {
        val before = direction.value ?: return null
        if (button != VoteDirection.Up && button != VoteDirection.Down) return null
        val next = if (button == direction) VoteDirection.None else button
        return Vote(score + (requireNotNull(next.value) - before), next)
    }
}
