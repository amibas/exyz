package net.exyz.app.model

internal enum class ActionPlacement { TITLE, IMAGE, HIDDEN }

internal data class CardActions(
    val bookmark: ActionPlacement = ActionPlacement.TITLE,
    val favorite: ActionPlacement = ActionPlacement.TITLE,
)
