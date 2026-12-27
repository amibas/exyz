package net.exyz.app.model

class SearchDialect(
    val metatagValues: Map<String, List<String>>,
    val extraMetatagPrefixes: List<String> = emptyList(),
    val explicitNewestOrder: String? = null,
) {
    internal val metatagPrefixes = (metatagValues.keys.map { "$it:" } + extraMetatagPrefixes).distinct()
}

private val BOOLEAN_VALUES = listOf("true", "false")

// Canonical values from the sorting section of https://e621.net/help/cheatsheet.
internal val E621_SEARCH_DIALECT = SearchDialect(
    metatagValues = mapOf(
        "order" to listOf(
            "id", "id_desc", "id_asc",
            "hot", "score", "score_asc", "favcount", "favcount_asc",
            "comment_count", "comment_count_asc", "comment_bumped", "comment_bumped_asc", "comment", "comment_asc",
            "mpixels", "mpixels_asc", "filesize", "filesize_asc", "landscape", "portrait",
            "change", "change_asc", "duration", "duration_asc", "random",
            "created", "created_asc", "updated", "updated_asc", "note", "note_asc",
            "tagcount", "tagcount_asc", "general_tags", "general_tags_asc", "artist_tags", "artist_tags_asc",
            "contributor_tags", "contributor_tags_asc", "copyright_tags", "copyright_tags_asc",
            "character_tags", "character_tags_asc", "species_tags", "species_tags_asc",
            "invalid_tags", "invalid_tags_asc", "meta_tags", "meta_tags_asc", "lore_tags", "lore_tags_asc", "md5", "md5_asc",
        ),
        "rating" to listOf("s", "q", "e"),
        "type" to listOf("jpg", "png", "gif", "webp", "mp4", "webm", "swf"),
        "status" to listOf("active", "pending", "deleted", "flagged", "modqueue", "any", "all"),
        "date" to listOf("today", "yesterday", "day", "week", "month", "year", "decade", "yesterweek", "yestermonth", "yesteryear"),
        "locked" to listOf("rating", "notes", "status"),
        "hasdescription" to BOOLEAN_VALUES,
        "hassource" to BOOLEAN_VALUES,
        "inpool" to BOOLEAN_VALUES,
        "parent" to listOf("any", "none"),
        "child" to listOf("any", "none"),
        "source" to listOf("none"),
    ),
    extraMetatagPrefixes = listOf(
        "age:", "score:", "favcount:", "comment_count:", "tagcount:", "id:", "width:", "height:", "ratio:", "mpixels:",
        "filesize:", "duration:", "user:", "user_id:", "favoritedby:", "pool:", "set:", "description:", "note:", "randseed:",
    ),
)

// Canonical values from the sorting section of https://blep.art/help/cheatsheet.
internal val BLEP_SEARCH_DIALECT = SearchDialect(
    metatagValues = mapOf(
        "order" to listOf(
            "random", "hot", "pending",
            "general_tags", "general_tags_asc", "artist_tags", "artist_tags_asc",
            "contributor_tags", "contributor_tags_asc", "copyright_tags", "copyright_tags_asc",
            "character_tags", "character_tags_asc", "species_tags", "species_tags_asc",
            "invalid_tags", "invalid_tags_asc", "meta_tags", "meta_tags_asc", "lore_tags", "lore_tags_asc",
            "id", "id_desc", "id_asc", "score", "score_asc", "md5", "md5_asc",
            "favcount", "favcount_asc", "note", "note_asc", "mpixels", "mpixels_asc",
            "filesize", "filesize_asc", "tagcount", "tagcount_asc", "change", "change_asc",
            "duration", "duration_asc", "created", "created_asc", "approved", "approved_asc",
            "updated", "updated_asc", "comment", "comment_asc", "comment_bumped", "comment_bumped_asc",
            "comment_count", "comment_count_asc", "deleted", "deleted_asc", "flagged", "flagged_asc",
        ),
        "rating" to listOf("s", "q", "e"),
        "type" to listOf("jpg", "png", "gif", "webp", "mp4", "webm"),
        "status" to listOf("active", "pending", "deleted", "flagged", "modqueue", "any"),
        "date" to listOf("today", "yesterday", "day", "week", "month", "year", "decade"),
        "locked" to listOf("rating", "notes", "status"),
        "hasdescription" to BOOLEAN_VALUES,
        "hassource" to BOOLEAN_VALUES,
        "parent" to listOf("any", "none"),
        "child" to listOf("any", "none"),
        "source" to listOf("none"),
    ),
    extraMetatagPrefixes = listOf(
        "filetype:", "age:", "score:", "favcount:", "comment_count:", "tagcount:", "id:", "width:", "height:", "ratio:",
        "mpixels:", "filesize:", "duration:", "user:", "user_id:", "favoritedby:", "fav:", "pool:", "set:", "description:",
        "note:", "randseed:", "upvote:", "downvote:", "voted:", "voteup:", "votedup:", "voteddown:", "upvoted:", "downvoted:",
    ),
    explicitNewestOrder = "order:id_desc",
)

// Canonical names from floof:cheatsheet, with descending order implicit unless specified.
internal val FLOOFGENS_SEARCH_DIALECT = SearchDialect(
    metatagValues = mapOf(
        "order" to listOf(
            "id", "id_desc", "id_asc", "hot", "random", "landscape", "portrait",
            "score", "score_asc", "favcount", "favcount_asc", "duration", "duration_asc",
            "mpixels", "mpixels_asc", "filesize", "filesize_asc", "ratio", "ratio_asc",
            "tagcount", "tagcount_asc", "note", "note_asc", "change", "change_asc", "md5", "md5_asc",
            "created", "created_asc", "updated", "updated_asc", "comment", "comment_asc",
            "comment_bumped", "comment_bumped_asc", "comment_count", "comment_count_asc",
            "general_tags", "general_tags_asc", "artist_tags", "artist_tags_asc",
            "contributor_tags", "contributor_tags_asc", "copyright_tags", "copyright_tags_asc",
            "character_tags", "character_tags_asc", "species_tags", "species_tags_asc",
            "invalid_tags", "invalid_tags_asc", "meta_tags", "meta_tags_asc", "lore_tags", "lore_tags_asc",
        ),
        "rating" to listOf("s", "q", "e"),
        "type" to listOf("jpg", "png", "gif", "mp4", "webm"),
        "status" to listOf("active", "pending", "deleted", "flagged", "modqueue", "any"),
        "date" to listOf("today", "yesterday", "day", "week", "month", "year", "decade", "yesterweek", "yestermonth", "yesteryear"),
        "hasdescription" to BOOLEAN_VALUES,
        "hassource" to BOOLEAN_VALUES,
        "inpool" to BOOLEAN_VALUES,
        "ratinglocked" to BOOLEAN_VALUES,
        "notelocked" to BOOLEAN_VALUES,
        "ischild" to BOOLEAN_VALUES,
        "isparent" to BOOLEAN_VALUES,
        "pending_replacements" to BOOLEAN_VALUES,
        "parent" to listOf("none"),
        "source" to listOf("none"),
    ),
    extraMetatagPrefixes = listOf(
        "filetype:", "age:", "score:", "favcount:", "comment_count:", "tagcount:", "id:", "width:", "height:", "ratio:",
        "mpixels:", "filesize:", "duration:", "user:", "user_id:", "approver:", "commenter:", "noter:", "noteupdater:",
        "deletedby:", "delreason:", "fav:", "favoritedby:", "pool:", "set:", "description:", "note:", "randseed:",
        "voted:", "votedup:", "upvote:", "voteddown:", "downvote:",
    ),
    explicitNewestOrder = "order:id_desc",
)
