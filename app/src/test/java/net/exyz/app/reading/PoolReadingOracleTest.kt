package net.exyz.app.reading

import net.exyz.app.reading.PoolReadingOracle.Action
import net.exyz.app.reading.PoolReadingOracle.Fact
import net.exyz.app.reading.PoolReadingOracle.Fact.*
import net.exyz.app.reading.PoolReadingOracle.LocalState
import net.exyz.app.reading.PoolReadingOracle.Mark
import net.exyz.app.reading.PoolReadingOracle.OnlineState
import net.exyz.app.reading.PoolReadingOracle.Outcome
import net.exyz.app.reading.PoolReadingOracle.Page
import net.exyz.app.reading.PoolReadingOracle.PageEvidence
import net.exyz.app.reading.PoolReadingOracle.Policy
import net.exyz.app.reading.PoolReadingOracle.Reason
import net.exyz.app.reading.PoolReadingOracle.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PoolReadingOracleTest {
    @Test
    fun movedPostWinsThenSearchForwardFromTheSavedSlotThenBackward() {
        val pool = PoolReadingOracle(
            listOf(7, 9, 5, 9, 8, 6),
            mapOf(7L to ONLINE, 9L to FILTERED, 5L to ONLINE, 8L to ONLINE, 6L to FILTERED),
        )
        assertEquals(listOf(Page(7, 0), Page(5, 2), Page(8, 4)), pool.read().readable)
        assertEquals(Page(8, 4), pool.read(Mark(8, 1)).selected)
        assertEquals(Page(5, 2), pool.read(Mark(99, 2)).selected)
        assertEquals(Page(5, 2), pool.read(Mark(9, 4)).selected)
        assertEquals(Page(8, 4), pool.read(Mark(6, 5)).selected)
        assertEquals(Page(7, 0), pool.read(Mark(8, 4, completed = true)).selected)
    }

    @Test
    fun inputMatrixCoversAllRequiredSizesAndDistinguishesOutcomes() {
        val sizes = listOf(0, 1, 11, 12, 13, 100, 1000)
        for (size in sizes) {
            val ids = (1L..size.toLong()).toList()
            val allOnline = ids.associateWith { ONLINE }
            val decision = PoolReadingOracle(ids, allOnline).read()
            if (size == 0) {
                assertEquals(Outcome.EMPTY_POOL, decision.outcome)
                assertNull(decision.selected)
                assertFalse(decision.canLoadMore)
            } else {
                assertEquals(Outcome.READY, decision.outcome)
                assertEquals(Page(1L, 0), decision.selected)
                assertFalse(decision.canLoadMore)
                assertEquals(size == 1, decision.canCompleteSelected)
                val last = PoolReadingOracle(ids, allOnline).read(Mark(size.toLong(), size - 1))
                assertEquals(Page(size.toLong(), size - 1), last.selected)
                assertTrue(last.canCompleteSelected)
            }
        }
        // Contiguous filtering on first batch keeps Load More and searches forward.
        val thirteen = (1L..13L).toList()
        val firstBatchFiltered = thirteen.associateWith { if (it <= 12L) FILTERED_SAFE else UNKNOWN }
        val filtered = PoolReadingOracle(thirteen, firstBatchFiltered).read()
        assertEquals(Outcome.LOADING, filtered.outcome)
        assertNull(filtered.selected)
        assertTrue(filtered.canLoadMore)
        assertEquals(Page(13L, 12), filtered.unresolvedTarget)
        assertEquals(12 until 13, filtered.targetBatch)
        assertTrue(Action.SearchNextReadable in filtered.actions)
    }

    @Test
    fun bookmarkSummaryWithCountAndNoIdsRemainsUnresolved() {
        val summary = PoolReadingOracle(rawIds = emptyList(), orderKnown = false, declaredCount = 100).read()
        assertEquals(Outcome.LOADING, summary.outcome)
        assertNull(summary.selected)
        assertFalse(summary.canCompleteSelected)

        val offlineSummary = PoolReadingOracle(
            rawIds = emptyList(),
            orderKnown = false,
            declaredCount = 100,
            policy = Policy(offlineOnly = true),
        ).read()
        assertEquals(Outcome.OFFLINE_UNAVAILABLE, offlineSummary.outcome)
    }

    @Test
    fun decisiveHundredPageCaseCoversDirectBatchFallbackAndRelocation() {
        val ids = (1L..100L).toList()
        // Pages 1..12 loaded; page 65 (slot 64) saved; rest unknown.
        val baseEvidence = ids.associateWith { id ->
            if (id <= 12L) PageEvidence(online = OnlineState.AVAILABLE("s"))
            else PageEvidence(online = OnlineState.NOT_LOADED)
        }.toMutableMap()

        val cold = PoolReadingOracle(ids, evidenceById = baseEvidence).read(Mark(65L, 64))
        assertEquals(Outcome.PARTIAL, cold.outcome)
        assertNull(cold.selected)
        assertEquals(Page(65L, 64), cold.unresolvedTarget)
        assertEquals(60 until 72, cold.targetBatch)
        assertFalse(cold.canCompleteSelected)

        // Omitted in batch -> requires individual confirmation, withholds stale local copy.
        val omittedEvidence = baseEvidence.toMutableMap()
        omittedEvidence[65L] = PageEvidence(
            online = OnlineState.OMITTED,
            local = LocalState.COMPLETE("s", setOf("safe_tag"), fileReadable = true),
        )
        val omitted = PoolReadingOracle(ids, evidenceById = omittedEvidence).read(Mark(65L, 64))
        assertNull(omitted.selected)
        assertEquals(Reason.OMITTED_IN_BATCH, omitted.decisions[64].reason)
        assertTrue(Action.RetryTarget(Page(65L, 64), individualConfirm = true) in omitted.actions)

        // Explicit refusal (403) blocks local fallback.
        val deniedEvidence = baseEvidence.toMutableMap()
        deniedEvidence[65L] = PageEvidence(
            online = OnlineState.ACCESS_DENIED("denied"),
            local = LocalState.COMPLETE("s", setOf("safe_tag"), fileReadable = true),
        )
        deniedEvidence[66L] = PageEvidence(online = OnlineState.AVAILABLE("s"))
        val denied = PoolReadingOracle(ids, evidenceById = deniedEvidence).read(Mark(65L, 64))
        assertEquals(Status.CONFIRMED_UNREADABLE, denied.decisions[64].status)
        assertEquals(Reason.ACCESS_DENIED, denied.decisions[64].reason)
        assertEquals(Page(66L, 65), denied.selected)

        // Timeout with eligible local media falls back cleanly per page.
        val timeoutWithLocal = baseEvidence.toMutableMap()
        timeoutWithLocal[65L] = PageEvidence(
            online = OnlineState.TRANSIENT_ERROR("network"),
            local = LocalState.COMPLETE("s", setOf("comic"), fileReadable = true),
        )
        val fallback = PoolReadingOracle(ids, evidenceById = timeoutWithLocal).read(Mark(65L, 64))
        assertEquals(Page(65L, 64), fallback.selected)
        assertEquals(Reason.LOCAL_FALLBACK, fallback.decisions[64].reason)

        // Timeout without local copy while page 66 is readable: preserve 65, offer retry + alternative 66.
        val timeoutNoLocal = baseEvidence.toMutableMap()
        timeoutNoLocal[65L] = PageEvidence(online = OnlineState.TRANSIENT_ERROR("network"))
        timeoutNoLocal[66L] = PageEvidence(online = OnlineState.AVAILABLE("s"))
        val timeout = PoolReadingOracle(ids, evidenceById = timeoutNoLocal).read(Mark(65L, 64))
        assertNull(timeout.selected)
        assertEquals(Page(65L, 64), timeout.unresolvedTarget)
        assertEquals(Page(66L, 65), timeout.alternative)
        assertTrue(Action.RetryTarget(Page(65L, 64), individualConfirm = false) in timeout.actions)
        assertTrue(Action.OpenAlternative(Page(66L, 65)) in timeout.actions)

        // Relocated Post 65 -> slot 67 (page 68) on next session.
        val reordered = ids.toMutableList().apply {
            remove(65L)
            add(67, 65L)
        }
        val movedEvidence = reordered.associateWith { PageEvidence(online = OnlineState.AVAILABLE("s")) }
        val relocated = PoolReadingOracle(reordered, evidenceById = movedEvidence).read(Mark(65L, 64))
        assertEquals(Page(65L, 67), relocated.selected)
    }

    @Test
    fun partialLocalDownloadPreservesOriginalPositionsAndNeverCompletesEarly() {
        val ids = (1L..30L).toList()
        val evidence = ids.associateWith { id ->
            PageEvidence(local = LocalState.COMPLETE("s", setOf("comic"), fileReadable = id != 29L))
        }
        val positions = ids.associateWith { (it - 1).toInt() }
        val oracle = PoolReadingOracle(
            rawIds = ids,
            declaredCount = 100,
            localPositions = positions,
            policy = Policy(offlineOnly = true),
            evidenceById = evidence,
        )
        val at30 = oracle.read(Mark(30L, 29))
        assertEquals(Page(30L, 29), at30.selected)
        assertFalse(at30.canCompleteSelected)
        // Missing file at 29 is excluded from readable and cannot be selected.
        assertFalse(at30.readable.any { it.postId == 29L })
        assertEquals(Status.CONFIRMED_UNREADABLE, at30.decisions[28].status)
        assertEquals(Reason.LOCAL_MISSING_FILE, at30.decisions[28].reason)
    }

    @Test
    fun policyTighteningAndCrossSiteIsolationApplyImmediately() {
        val evidence = mapOf(
            1L to PageEvidence(local = LocalState.COMPLETE("s", setOf("blocked"), fileReadable = true)),
            2L to PageEvidence(local = LocalState.COMPLETE("e", setOf("ok"), fileReadable = true)),
            3L to PageEvidence(local = LocalState.COMPLETE(null, emptySet(), fileReadable = true)),
        )
        val tightened = PoolReadingOracle(
            rawIds = listOf(1L, 2L, 3L),
            siteId = "blep",
            policy = Policy(safeMode = true, blacklistTags = setOf("blocked"), offlineOnly = true),
            evidenceById = evidence,
        ).read()
        assertEquals(Outcome.OFFLINE_UNAVAILABLE, tightened.outcome)
        assertTrue(tightened.readable.isEmpty())
        assertEquals(Reason.FILTERED_BLACKLIST, tightened.decisions[0].reason)
        assertEquals(Reason.FILTERED_SAFE_MODE, tightened.decisions[1].reason)
        assertEquals(Reason.FILTERED_SAFE_MODE, tightened.decisions[2].reason)

        // Site-level denial overrides even eligible local files.
        val siteDenied = PoolReadingOracle(
            rawIds = listOf(1L),
            siteId = "e621",
            policy = Policy(siteAccessDenied = true, offlineOnly = true),
            evidenceById = mapOf(1L to PageEvidence(local = LocalState.COMPLETE("s", setOf("ok")))),
        ).read()
        assertEquals(Reason.ACCESS_DENIED, siteDenied.decisions.single().reason)
        assertTrue(siteDenied.readable.isEmpty())

        // Cross-Site identical ID progress mark is ignored.
        val crossSite = PoolReadingOracle(
            rawIds = listOf(1L, 2L, 3L),
            siteId = "blep",
            facts = mapOf(1L to ONLINE, 2L to ONLINE, 3L to ONLINE),
        ).read(Mark(postId = 3L, slot = 2, siteId = "e621"))
        assertEquals(Page(1L, 0), crossSite.selected)
    }

    @Test
    fun fixedSeedDifferentialFuzzChecksCoreInvariantsAndShrinksDiscrepancies() {
        val rng = Random(149155L)
        val allFacts = Fact.entries.filterNot { it == LOCAL }
        repeat(400) {
            val size = listOf(0, 1, 2, 11, 12, 13, 25, 100).let { it[rng.nextInt(it.size)] }
            val rawIds = MutableList(size) { rng.nextInt(maxOf(1, size)).toLong() + 1L }
            val facts = rawIds.distinct().associateWith { allFacts[rng.nextInt(allFacts.size)] }
            val mark = if (rng.nextBoolean() && size > 0) {
                val id = if (rng.nextBoolean()) rawIds[rng.nextInt(rawIds.size)] else size + 50L
                Mark(id, rng.nextInt(size), completed = rng.nextInt(5) == 0)
            } else null

            val oracle = PoolReadingOracle(rawIds, facts)
            val d = oracle.read(mark)

            // Invariant 1: readable IDs are unique and in first-seen Pool order.
            assertEquals(d.readable.map { it.postId }.distinct(), d.readable.map { it.postId })
            val slots = d.readable.map { it.slot }
            assertEquals(slots.sorted(), slots)

            // Invariant 2: selected page is always readable; unknown never displayed.
            d.selected?.let { sel ->
                val idx = d.decisions.indexOfFirst { it.page == sel }
                assertEquals(Status.READABLE, d.decisions[idx].status)
                assertTrue(sel in d.readable)
            }

            // Invariant 3: completion requires no unknown page after selected.
            if (d.canCompleteSelected) {
                val sel = requireNotNull(d.selected)
                val idx = d.decisions.indexOfFirst { it.page == sel }
                for (i in idx + 1 until d.decisions.size) {
                    assertEquals(Status.CONFIRMED_UNREADABLE, d.decisions[i].status)
                }
            }

            // Invariant 4: Load More stays available whenever any page is unknown online.
            val anyUnknown = d.decisions.any { it.status == Status.UNKNOWN }
            assertEquals(anyUnknown, d.canLoadMore)
        }

        // Verify minimal counterexample shrinker isolates a deliberate oracle deviation.
        val buggy: (List<Long>, Map<Long, Fact>, Mark?) -> Page? = { ids, facts, mark ->
            // Intentional bug: treats OMITTED as FILTERED and skips it to the next page.
            val fixedFacts = facts.mapValues { (_, f) -> if (f == OMITTED) FILTERED else f }
            PoolReadingOracle(ids, fixedFacts).read(mark).selected
        }
        val counterexample = findMinimalDiscrepancy(
            seed = 42L,
            trials = 200,
            candidate = buggy,
        )
        assertNotNull(counterexample)
        assertTrue(counterexample!!.rawIds.size <= 3)
        assertTrue(counterexample.facts.values.contains(OMITTED))
    }

    internal data class Counterexample(
        val rawIds: List<Long>,
        val facts: Map<Long, Fact>,
        val mark: Mark?,
        val expected: Page?,
        val actual: Page?,
    )

    private fun findMinimalDiscrepancy(
        seed: Long,
        trials: Int,
        candidate: (List<Long>, Map<Long, Fact>, Mark?) -> Page?,
    ): Counterexample? {
        val rng = Random(seed)
        val poolFacts = listOf(ONLINE, FILTERED, OMITTED, TRANSIENT_ERROR, DENIED)
        repeat(trials) {
            val ids = List(rng.nextInt(12) + 1) { rng.nextInt(15).toLong() + 1L }
            val facts = ids.distinct().associateWith { poolFacts[rng.nextInt(poolFacts.size)] }
            val mark = Mark(ids[rng.nextInt(ids.size)], rng.nextInt(ids.size))
            val expected = PoolReadingOracle(ids, facts).read(mark).selected
            val actual = candidate(ids, facts, mark)
            if (expected != actual) {
                return shrink(ids, facts, mark, candidate)
            }
        }
        return null
    }

    private fun shrink(
        ids: List<Long>,
        facts: Map<Long, Fact>,
        mark: Mark?,
        candidate: (List<Long>, Map<Long, Fact>, Mark?) -> Page?,
    ): Counterexample {
        var curIds = ids
        var curFacts = facts
        var improved = true
        while (improved) {
            improved = false
            for (i in curIds.indices) {
                if (curIds.size <= 1) break
                val nextIds = curIds.toMutableList().apply { removeAt(i) }
                val nextFacts = curFacts.filterKeys { it in nextIds }
                val exp = PoolReadingOracle(nextIds, nextFacts).read(mark).selected
                val act = candidate(nextIds, nextFacts, mark)
                if (exp != act) {
                    curIds = nextIds
                    curFacts = nextFacts
                    improved = true
                    break
                }
            }
        }
        return Counterexample(
            rawIds = curIds,
            facts = curFacts,
            mark = mark,
            expected = PoolReadingOracle(curIds, curFacts).read(mark).selected,
            actual = candidate(curIds, curFacts, mark),
        )
    }
}
