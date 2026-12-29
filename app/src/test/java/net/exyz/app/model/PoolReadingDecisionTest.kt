package net.exyz.app.model

import net.exyz.app.reading.PoolReadingOracle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PoolReadingDecisionTest {
    private fun post(
        id: Long,
        rating: String = "s",
        tags: List<String> = listOf("comic"),
        artists: List<String> = listOf("artist"),
        uploaderId: Long = 10L,
        uploaderName: String = "uploader",
        original: String = "https://example.test/$id.png",
        site: Site = Site.E621,
    ) = Post(
        id = id,
        preview = "",
        sample = "",
        original = original,
        video = "",
        ext = "png",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = artists,
        tags = tags,
        description = "",
        favorited = false,
        site = site,
        uploaderId = uploaderId,
        uploaderName = uploaderName,
    )

    @Test
    fun storedCopyCannotReplaceAnUnattemptedOnlineRequest() {
        val snapshot = PoolOrderSnapshot(Site.E621, 1, 1, listOf(65L))
        val local = PoolLocalEvidence.Complete("s", setOf("comic"), downloadMetadata = true)
        val decision = evaluatePoolReading(snapshot, mapOf(65L to PoolPageEvidence(local = local)), PoolReadingPolicy(true, Blacklist("")))
        assertNull(decision.selected)
        assertEquals(PoolPageReason.NOT_LOADED, decision.decisionFor(65)?.reason)
        assertEquals(65L, decision.unresolvedTarget?.postId)
    }

    @Test
    fun matchesOracleOnSummaryOnlyAndEmptyAndSizeMatrix() {
        val summaryOnly = PoolOrderSnapshot.from(
            PoolSummary(10, "Saved", "", "series", true, 100, emptyList(), summaryOnly = true),
            Site.E621,
            orderVersion = 1L,
        )
        assertFalse(summaryOnly.orderKnown)
        val loading = evaluatePoolReading(summaryOnly, emptyMap(), PoolReadingPolicy(safe = false, rules = Blacklist("")), null)
        assertEquals(PoolReadOutcome.LOADING, loading.outcome)
        assertNull(loading.selected)
        assertFalse(loading.canCompleteSelected)

        val offlineSummary = evaluatePoolReading(
            summaryOnly,
            emptyMap(),
            PoolReadingPolicy(safe = false, rules = Blacklist(""), offlineOnly = true),
            null,
        )
        assertEquals(PoolReadOutcome.OFFLINE_UNAVAILABLE, offlineSummary.outcome)

        val empty = PoolOrderSnapshot.from(
            PoolSummary(11, "Empty", "", "series", true, 0, emptyList()),
            Site.E621,
            orderVersion = 1L,
        )
        assertEquals(
            PoolReadOutcome.EMPTY_POOL,
            evaluatePoolReading(empty, emptyMap(), PoolReadingPolicy(false, Blacklist("")), null).outcome,
        )

        for (size in listOf(0, 1, 11, 12, 13, 100, 1000)) {
            val ids = (1L..size.toLong()).toList()
            val evidence = ids.associateWith {
                PoolPageEvidence(online = PoolOnlineEvidence.Available(post(it)))
            }
            val oracleEvidence = ids.associateWith {
                PoolReadingOracle.PageEvidence(online = PoolReadingOracle.OnlineState.AVAILABLE("s", setOf("comic")))
            }
            val snapshot = PoolOrderSnapshot(Site.E621, 1L, 1L, ids)
            val prod = evaluatePoolReading(snapshot, evidence, PoolReadingPolicy(false, Blacklist("")), null)
            val oracle = PoolReadingOracle(ids, evidenceById = oracleEvidence).read()
            assertEquals("size=$size outcome", oracle.outcome.name, prod.outcome.name)
            assertEquals("size=$size selected", oracle.selected?.postId, prod.selected?.postId)
            assertEquals("size=$size ordered", oracle.orderedIds, prod.orderedIds)
        }
    }

    @Test
    fun deduplicatesDeterministicallyAndBuildsIndexMap() {
        val raw = listOf(10L, 20L, 10L, 30L, 20L, 40L)
        val snapshot = PoolOrderSnapshot(Site.E621, 7L, 1L, raw)
        assertEquals(listOf(10L, 20L, 30L, 40L), snapshot.orderedIds)
        assertEquals(0, snapshot.slotOf(10L))
        assertEquals(1, snapshot.slotOf(20L))
        assertEquals(3, snapshot.slotOf(30L))
        assertEquals(5, snapshot.slotOf(40L))
        assertNull(snapshot.slotOf(99L))
        assertEquals(0, snapshot.denseIndexOf(10L))
        assertEquals(2, snapshot.denseIndexOf(30L))
        assertEquals(3, snapshot.denseIndexOf(40L))
    }

    @Test
    fun reanchorsBySiteAndPostIdAfterReorderFromPage65To68AndFallsBackToOriginalSlotWhenRemoved() {
        val idsV1 = (1L..100L).toList()
        val moved = idsV1.toMutableList().apply {
            remove(65L)
            add(67, 65L)
        }
        val snapshotV1 = PoolOrderSnapshot(Site.E621, 7L, orderVersion = 1L, rawIds = idsV1)
        val snapshotV2 = PoolOrderSnapshot(Site.E621, 7L, orderVersion = 2L, rawIds = moved)
        val evidence = idsV1.associateWith { PoolPageEvidence(online = PoolOnlineEvidence.Available(post(it))) }
        val policy = PoolReadingPolicy(safe = false, rules = Blacklist(""))
        val progress = ReadingProgress(Site.E621, 7L, lastPostId = 65L, lastPageIndex = 64, totalPosts = 100, completed = false, updatedAt = 1L)

        // Frozen v1 keeps page 65 at slot 64.
        val v1 = evaluatePoolReading(snapshotV1, evidence, policy, progress)
        assertEquals(PoolPageRef(65L, 64), v1.selected)

        // Re-entry with v2 refreshes order and relocates post 65 to slot 67 (page 68).
        val v2 = evaluatePoolReading(snapshotV2, evidence, policy, progress)
        assertEquals(PoolPageRef(65L, 67), v2.selected)

        // Progress from another Site is ignored (starts at first readable page).
        val otherSite = evaluatePoolReading(snapshotV2, evidence, policy, progress.copy(site = Site.BLEP))
        assertEquals(PoolPageRef(1L, 0), otherSite.selected)

        // Removed saved Post falls back to saved original position.
        val removedIds = idsV1.filterNot { it == 65L }
        val removedSnapshot = PoolOrderSnapshot(Site.E621, 7L, orderVersion = 3L, rawIds = removedIds)
        val removed = evaluatePoolReading(removedSnapshot, evidence, policy, progress)
        assertEquals(PoolPageRef(66L, 64), removed.selected)
    }

    @Test
    fun policyAndRevocationChangesApplyImmediatelyInsideFrozenOrderWithoutMixingSnapshots() {
        val ids = listOf(1L, 2L, 3L)
        val snapshot = PoolOrderSnapshot(Site.E621, 5L, orderVersion = 1L, rawIds = ids)
        val evidence = mapOf(
            1L to PoolPageEvidence(
                online = PoolOnlineEvidence.Available(post(1L, rating = "s", tags = listOf("ok"), uploaderId = 50L, uploaderName = "bob")),
                local = PoolLocalEvidence.Complete(rating = "s", tags = setOf("ok"), uploaderId = 50L, uploaderName = "bob", fileReadable = true),
            ),
            2L to PoolPageEvidence(
                online = PoolOnlineEvidence.Available(post(2L, rating = "e", tags = listOf("wolf"))),
                local = PoolLocalEvidence.Complete(rating = "e", tags = setOf("wolf"), fileReadable = true),
            ),
            3L to PoolPageEvidence(
                online = PoolOnlineEvidence.Available(post(3L, rating = "s", tags = listOf("ok"))),
            ),
        )
        val progress = ReadingProgress(Site.E621, 5L, 1L, 0, 3, false, 1L)

        val open = evaluatePoolReading(snapshot, evidence, PoolReadingPolicy(safe = false, rules = Blacklist("")), progress)
        assertEquals(PoolPageRef(1L, 0), open.selected)

        // Author blocking hides post 1 immediately even with a readable local copy.
        val authorBlocked = evaluatePoolReading(
            snapshot,
            evidence,
            PoolReadingPolicy(safe = false, rules = Blacklist("username:bob"), blockAuthors = true),
            progress,
        )
        assertEquals(PoolPageStatus.CONFIRMED_UNREADABLE, authorBlocked.decisions[0].status)
        assertEquals(PoolPageReason.FILTERED_AUTHOR, authorBlocked.decisions[0].reason)
        assertEquals(PoolPageRef(2L, 1), authorBlocked.selected)

        // Safe mode + author blocking skips 1 & 2 and selects 3.
        val safeAndAuthor = evaluatePoolReading(
            snapshot,
            evidence,
            PoolReadingPolicy(safe = true, rules = Blacklist("username:bob"), blockAuthors = true),
            progress,
        )
        assertEquals(PoolPageRef(3L, 2), safeAndAuthor.selected)

        // Revocation blocks both online and local copy immediately.
        val revoked = evaluatePoolReading(
            snapshot,
            evidence,
            PoolReadingPolicy(safe = false, rules = Blacklist(""), revokedIds = setOf(1L)),
            progress,
        )
        assertEquals(PoolPageStatus.CONFIRMED_UNREADABLE, revoked.decisions[0].status)
        assertEquals(PoolPageReason.REVOKED, revoked.decisions[0].reason)
        assertEquals(PoolPageRef(2L, 1), revoked.selected)

        // Site access denial blocks everything immediately.
        val siteDenied = evaluatePoolReading(
            snapshot,
            evidence,
            PoolReadingPolicy(safe = false, rules = Blacklist(""), siteAccessDenied = true),
            progress,
        )
        assertEquals(PoolReadOutcome.FILTERED_ALL, siteDenied.outcome)
        assertNull(siteDenied.selected)
        assertTrue(siteDenied.decisions.all { it.reason == PoolPageReason.ACCESS_DENIED })
    }

    @Test
    fun unavailableFileOrBatchRefusalCannotProveTheEndOfThePool() {
        val order = PoolOrderSnapshot(Site.E621, 1, 1, listOf(1L, 2L), declaredCount = 2)
        val first = PoolPageEvidence(PoolOnlineEvidence.Available(post(1)), PoolLocalEvidence.Complete("s", emptySet()))
        fun complete(next: PoolPageEvidence, offline: Boolean = false) = evaluatePoolReading(
            order, mapOf(1L to first, 2L to next), PoolReadingPolicy(true, Blacklist(""), offlineOnly = offline),
        ).canCompleteSelected

        assertFalse(complete(PoolPageEvidence(local = PoolLocalEvidence.Complete("s", emptySet(), fileReadable = false)), true))
        val refusal = PoolPageEvidence(PoolOnlineEvidence.AccessDenied())
        assertFalse(complete(refusal))
        assertTrue(complete(refusal.copy(confirmedIndividual = true)))
        assertFalse(complete(PoolPageEvidence(PoolOnlineEvidence.Omitted)))
        assertFalse(complete(PoolPageEvidence(PoolOnlineEvidence.TransientError())))
        assertFalse(complete(PoolPageEvidence(PoolOnlineEvidence.Available(post(2, original = "")))))
        assertTrue(complete(PoolPageEvidence(PoolOnlineEvidence.Available(post(2, rating = "e")))))
    }
    @Test
    fun separatesUnknownFromUnreadableAndGuardsPartialCompletion() {
        val ids = (1L..100L).toList()
        val snapshot = PoolOrderSnapshot(Site.E621, 7L, 1L, ids, orderKnown = true, declaredCount = 100L)
        val evidence = HashMap<Long, PoolPageEvidence>()
        for (id in 1L..12L) evidence[id] = PoolPageEvidence(online = PoolOnlineEvidence.Available(post(id)))
        evidence[65L] = PoolPageEvidence(online = PoolOnlineEvidence.Omitted)
        evidence[66L] = PoolPageEvidence(online = PoolOnlineEvidence.Available(post(66L)))
        val progress = ReadingProgress(Site.E621, 7L, 65L, 64, 100, false, 1L)

        val omitted = evaluatePoolReading(snapshot, evidence, PoolReadingPolicy(false, Blacklist("")), progress)
        assertEquals(PoolReadOutcome.PARTIAL, omitted.outcome)
        assertEquals("omitted saved page", PoolPageStatus.UNKNOWN, omitted.decisionFor(65)?.status)
        assertNull(omitted.selected)
        assertEquals(PoolPageRef(65L, 64), omitted.unresolvedTarget)
        assertEquals(PoolPageRef(66L, 65), omitted.alternative)
        assertEquals(60 until 72, omitted.targetBatch)

        // Partial local download (30 of 100) cannot prove completion at page 30.
        val partialIds = (1L..30L).toList()
        val partialSnapshot = PoolOrderSnapshot(Site.E621, 7L, 1L, partialIds, orderKnown = true, declaredCount = 100L)
        val localEvidence = partialIds.associateWith {
            PoolPageEvidence(local = PoolLocalEvidence.Complete(rating = "s", tags = setOf("comic"), fileReadable = true))
        }
        val partial = evaluatePoolReading(
            partialSnapshot,
            localEvidence,
            PoolReadingPolicy(true, Blacklist(""), offlineOnly = true),
            ReadingProgress(Site.E621, 7L, 30L, 29, 100, false, 1L),
        )
        assertEquals(PoolPageRef(30L, 29), partial.selected)
        assertFalse("30 downloaded pages cannot prove the end of 100", partial.canCompleteSelected)
    }

    @Test
    fun distinguishesBatchFailureFromConfirmedIndividualRefusalAndWithholdsOmittedLocalCopy() {
        val snapshot = PoolOrderSnapshot(Site.E621, 9L, 1L, listOf(1L, 2L, 3L, 4L))
        val local1 = PoolLocalEvidence.Complete(rating = "s", tags = setOf("comic"), fileReadable = true)
        val evidence = mapOf(
            1L to PoolPageEvidence(online = PoolOnlineEvidence.Omitted, local = local1, confirmedIndividual = false),
            2L to PoolPageEvidence(online = PoolOnlineEvidence.AccessDenied("denied"), confirmedIndividual = false),
            3L to PoolPageEvidence(online = PoolOnlineEvidence.AccessDenied("denied"), confirmedIndividual = true),
            4L to PoolPageEvidence(online = PoolOnlineEvidence.ConfirmedAbsent, confirmedIndividual = true),
        )
        val decision = evaluatePoolReading(
            snapshot = snapshot,
            evidenceById = evidence,
            policy = PoolReadingPolicy(safe = true, rules = Blacklist("")),
            progress = ReadingProgress(Site.E621, 9L, 1L, 0, 4, false, 1L),
        )
        val d1 = decision.decisionFor(1L)!!
        assertEquals(PoolPageStatus.UNKNOWN, d1.status)
        assertEquals(PoolPageReason.OMITTED_IN_BATCH, d1.reason)
        assertEquals(PoolPageSource.NONE, d1.source)
        assertFalse(d1.confirmedIndividual)

        val d2 = decision.decisionFor(2L)!!
        assertEquals(PoolPageStatus.UNKNOWN, d2.status)
        assertEquals(PoolPageReason.ACCESS_DENIED, d2.reason)
        assertFalse(d2.confirmedIndividual)

        val d3 = decision.decisionFor(3L)!!
        assertEquals(PoolPageStatus.CONFIRMED_UNREADABLE, d3.status)
        assertEquals(PoolPageReason.ACCESS_DENIED, d3.reason)
        assertTrue(d3.confirmedIndividual)

        val d4 = decision.decisionFor(4L)!!
        assertEquals(PoolPageStatus.CONFIRMED_UNREADABLE, d4.status)
        assertEquals(PoolPageReason.CONFIRMED_ABSENT, d4.reason)
        assertTrue(d4.confirmedIndividual)
    }

    @Test
    fun differentialCheckAgainstOracleWithFixedSeed() {
        val rng = Random(156_2026)
        for (trial in 0 until 60) {
            val size = listOf(1, 2, 5, 12, 13, 25)[rng.nextInt(6)]
            val rawIds = List(size) { (rng.nextInt(1, size + 1)).toLong() }
            val safe = rng.nextBoolean()
            val blacklist = if (rng.nextBoolean()) setOf("bad") else emptySet()
            val offlineOnly = rng.nextBoolean()
            val siteDenied = rng.nextInt(10) == 0
            val declaredCount = if (rng.nextBoolean()) size + rng.nextInt(0, 10) else size

            val oracleEvidence = HashMap<Long, PoolReadingOracle.PageEvidence>()
            val prodEvidence = HashMap<Long, PoolPageEvidence>()
            for (id in rawIds.distinct()) {
                val onlineKind = rng.nextInt(7)
                val localKind = rng.nextInt(5)
                val oRating = if (rng.nextBoolean()) "s" else "e"
                val oTags = if (rng.nextBoolean()) setOf("bad") else setOf("ok")
                val oOnline = when (onlineKind) {
                    0 -> PoolReadingOracle.OnlineState.NOT_LOADED
                    1 -> PoolReadingOracle.OnlineState.AVAILABLE(oRating, oTags, hasMedia = true)
                    2 -> PoolReadingOracle.OnlineState.AVAILABLE(oRating, oTags, hasMedia = false)
                    3 -> PoolReadingOracle.OnlineState.OMITTED
                    4 -> PoolReadingOracle.OnlineState.TRANSIENT_ERROR("timeout")
                    5 -> PoolReadingOracle.OnlineState.ACCESS_DENIED("denied")
                    else -> PoolReadingOracle.OnlineState.CONFIRMED_ABSENT
                }
                val pOnline = when (onlineKind) {
                    0 -> PoolOnlineEvidence.NotLoaded
                    1 -> PoolOnlineEvidence.Available(post(id, rating = oRating, tags = oTags.toList()))
                    2 -> PoolOnlineEvidence.Available(post(id, rating = oRating, tags = oTags.toList(), original = ""))
                    3 -> PoolOnlineEvidence.Omitted
                    4 -> PoolOnlineEvidence.TransientError("timeout")
                    5 -> PoolOnlineEvidence.AccessDenied("denied")
                    else -> PoolOnlineEvidence.ConfirmedAbsent
                }
                val lRating = if (rng.nextBoolean()) "s" else if (rng.nextBoolean()) "e" else null
                val lTags = if (rng.nextBoolean()) setOf("ok") else if (rng.nextBoolean()) setOf("bad") else emptySet()
                val lReadable = rng.nextBoolean()
                val oLocal = when (localKind) {
                    0 -> PoolReadingOracle.LocalState.NONE
                    1 -> PoolReadingOracle.LocalState.COMPLETE(lRating, lTags, lReadable)
                    2 -> PoolReadingOracle.LocalState.NOT_DONE
                    3 -> PoolReadingOracle.LocalState.INCOMPLETE_META
                    else -> PoolReadingOracle.LocalState.COMPLETE("s", setOf("ok"), true)
                }
                val pLocal = when (localKind) {
                    0 -> PoolLocalEvidence.None
                    1 -> PoolLocalEvidence.Complete(rating = lRating, tags = lTags, fileReadable = lReadable)
                    2 -> PoolLocalEvidence.NotDone
                    3 -> PoolLocalEvidence.IncompleteMetadata
                    else -> PoolLocalEvidence.Complete(rating = "s", tags = setOf("ok"), fileReadable = true)
                }
                oracleEvidence[id] = PoolReadingOracle.PageEvidence(oOnline, oLocal, confirmedIndividual = oOnline is PoolReadingOracle.OnlineState.ACCESS_DENIED)
                prodEvidence[id] = PoolPageEvidence(pOnline, pLocal, confirmedIndividual = pOnline is PoolOnlineEvidence.AccessDenied)
            }

            val markId = if (rng.nextBoolean()) rawIds[rng.nextInt(rawIds.size)] else 999L
            val markSlot = rng.nextInt(0, size + 2)
            val completed = rng.nextBoolean()
            fun mismatch(ids: List<Long>, known: Set<Long>, mark: PoolReadingOracle.Mark?): AssertionError? = try {
                val oracle = PoolReadingOracle(
                    rawIds = ids,
                    declaredCount = declaredCount,
                    policy = PoolReadingOracle.Policy(safe, blacklist, offlineOnly, siteDenied),
                    evidenceById = oracleEvidence.filterKeys { it in known },
                ).read(mark)

                val snapshot = PoolOrderSnapshot(Site.E621, 1L, 1L, ids, orderKnown = true, declaredCount = declaredCount.toLong())
                val prod = evaluatePoolReading(
                    snapshot = snapshot,
                    evidenceById = prodEvidence.filterKeys { it in known },
                    policy = PoolReadingPolicy(safe, Blacklist(blacklist.joinToString("\n")), offlineOnly = offlineOnly, siteAccessDenied = siteDenied),
                    progress = mark?.let { ReadingProgress(Site.E621, 1L, it.postId, it.slot, declaredCount, it.completed, 1L) },
                )

                assertEquals("orderedIds", oracle.orderedIds, prod.orderedIds)
                assertEquals("outcome", oracle.outcome.name, prod.outcome.name)
                assertEquals("selected", oracle.selected?.postId, prod.selected?.postId)
                assertEquals("selectedSlot", oracle.selected?.slot, prod.selected?.slot)
                assertEquals("unresolved", oracle.unresolvedTarget?.postId, prod.unresolvedTarget?.postId)
                assertEquals("alt", oracle.alternative?.postId, prod.alternative?.postId)
                assertEquals("canComplete", oracle.canCompleteSelected, prod.canCompleteSelected)
                assertEquals("targetBatch", oracle.targetBatch, prod.targetBatch)
                assertEquals(
                    "decisions",
                    oracle.decisions.map { Triple(it.page.postId, it.status.name, it.reason.name) },
                    prod.decisions.map { Triple(it.page.postId, it.status.name, it.reason.name) },
                )
                null
            } catch (failure: AssertionError) {
                failure
            }
            var ids = rawIds
            var known: Set<Long> = oracleEvidence.keys
            var mark: PoolReadingOracle.Mark? = PoolReadingOracle.Mark(markId, markSlot, completed)
            val failure = mismatch(ids, known, mark) ?: continue
            fun reproduces(order: List<Long>, evidence: Set<Long>, event: PoolReadingOracle.Mark?): Boolean =
                mismatch(order, evidence, event)?.message?.substringBefore(" expected") == failure.message?.substringBefore(" expected")
            // Delete one order entry, observation or resume event at a time until no further reduction works.
            do {
                val before = ids.size + known.size + if (mark == null) 0 else 1
                for (i in ids.indices.reversed()) {
                    val reduced = ids.toMutableList().apply { removeAt(i) }
                    if (reproduces(reduced, known, mark)) ids = reduced
                }
                for (id in known) if (reproduces(ids, known - id, mark)) known = known - id
                if (mark != null && reproduces(ids, known, null)) mark = null
            } while (before > ids.size + known.size + if (mark == null) 0 else 1)
            val events = oracleEvidence.filterKeys { it in known }
            throw AssertionError(
                "seed=1562026 trial=$trial order=$ids declared=$declaredCount safe=$safe blacklist=$blacklist " +
                    "offline=$offlineOnly denied=$siteDenied events=[observe $events, resume $mark]",
                mismatch(ids, known, mark),
            )
        }
    }
}
