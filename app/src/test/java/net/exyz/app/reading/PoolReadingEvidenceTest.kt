package net.exyz.app.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the recorded #155 measurement evidence and key invariants of the recommended design. */
class PoolReadingEvidenceTest {
    @Test
    fun recordedMeasurementsFlagSimulatedTimeAndCoverAllFourTradeoffs() {
        val stream = javaClass.classLoader?.getResourceAsStream("reading/issue155_measurements.json")
        assertNotNull("Expected issue155_measurements.json in test resources", stream)
        val root = Json.parseToJsonElement(stream!!.bufferedReader().use { it.readText() }).jsonObject

        assertTrue(root.getValue("simulatedTime").jsonPrimitive.boolean)
        assertTrue(root.getValue("notDevicePerformance").jsonPrimitive.boolean)

        val recommended = root.getValue("recommended").jsonObject
        assertEquals("A1_shared_session_singleflight_raw", recommended.getValue("stateOwnership").jsonPrimitive.content)
        assertEquals("B1_direct_only", recommended.getValue("directJumpPrefetch").jsonPrimitive.content)
        assertEquals("C2_post_cache_batched_miss", recommended.getValue("reuseGranularity").jsonPrimitive.content)
        assertEquals("D2_order_snapshot_plus_index_map", recommended.getValue("cacheLookup").jsonPrimitive.content)

        val rows = root.getValue("measurements").jsonArray.map { it.jsonObject }
        val dimensions = rows.map { it.getValue("dimension").jsonPrimitive.content }.toSet()
        assertEquals(
            setOf("state_ownership", "direct_jump_prefetch", "reuse_granularity", "cache_lookup"),
            dimensions,
        )
        // Selected A1 beats A0 on invariants and duplicates.
        val a0 = rows.first { it.getValue("variant").jsonPrimitive.content == "A0_controller_per_screen_query_key" }
        val a1 = rows.first { it.getValue("variant").jsonPrimitive.content == "A1_shared_session_singleflight_raw" }
        assertFalse(a0.getValue("invariantsPassed").jsonPrimitive.boolean)
        assertTrue(a1.getValue("invariantsPassed").jsonPrimitive.boolean)
        assertTrue(a1.getValue("requests").jsonPrimitive.content.toInt() < a0.getValue("requests").jsonPrimitive.content.toInt())

        // Selected B1 uses fewer requests and state than sequential baseline B0 and prefetch B2 on cold jump.
        val b0 = rows.first { it.getValue("variant").jsonPrimitive.content == "B0_sequential_baseline" }
        val b1 = rows.first {
            it.getValue("variant").jsonPrimitive.content == "B1_direct_only" &&
                it.getValue("scenario").jsonPrimitive.content == "cold_jump_p65"
        }
        val b2 = rows.first {
            it.getValue("variant").jsonPrimitive.content == "B2_direct_plus_neighbors" &&
                it.getValue("scenario").jsonPrimitive.content == "cold_jump_p65"
        }
        assertTrue(b1.getValue("requests").jsonPrimitive.content.toInt() < b0.getValue("requests").jsonPrimitive.content.toInt())
        assertTrue(b1.getValue("requests").jsonPrimitive.content.toInt() < b2.getValue("requests").jsonPrimitive.content.toInt())

        // Selected C2 eliminates duplicate Posts on overlapping reorder without C3's single-Post request explosion.
        val c1 = rows.first { it.getValue("variant").jsonPrimitive.content == "C1_batch_exact_key_reuse" }
        val c2 = rows.first { it.getValue("variant").jsonPrimitive.content == "C2_post_cache_batched_miss" }
        val c3 = rows.first { it.getValue("variant").jsonPrimitive.content == "C3_single_post_only" }
        assertEquals(0, c2.getValue("duplicatePosts").jsonPrimitive.content.toInt())
        assertTrue(c1.getValue("duplicatePosts").jsonPrimitive.content.toInt() > 0)
        assertTrue(c2.getValue("requests").jsonPrimitive.content.toInt() < c3.getValue("requests").jsonPrimitive.content.toInt())

        // Selected D2 keeps 1000-page lookup strictly linear across N probes (vs O(N^2) linear scan).
        val d0 = rows.first {
            it.getValue("variant").jsonPrimitive.content == "D0_linear_list_scan" &&
                it.getValue("scenario").jsonPrimitive.content == "n_1000_full_probe"
        }
        val d2 = rows.first {
            it.getValue("variant").jsonPrimitive.content == "D2_order_snapshot_plus_index_map" &&
                it.getValue("scenario").jsonPrimitive.content == "n_1000_full_probe"
        }
        assertEquals(1000, d2.getValue("lookupOps").jsonPrimitive.content.toInt())
        assertTrue(d2.getValue("lookupOps").jsonPrimitive.content.toInt() < d0.getValue("lookupOps").jsonPrimitive.content.toInt())
    }
}
