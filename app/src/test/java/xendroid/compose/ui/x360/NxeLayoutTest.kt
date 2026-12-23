package xendroid.compose.ui.x360

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NxeLayoutTest {
    private fun tile(key: String) = X360TileSpec(key, X360Cell(0, 0), X360Look.Note(key), {})

    @Test fun theFrontTileIsTheLargestAndTheOthersRecede() {
        val front = nxeSlot(0f)
        assertEquals(NxeSlot(0f, 0f, NXE_TILE_W, 1f), front)
        for (i in 1 until NXE_VISIBLE) {
            val a = nxeSlot(i - 1f)
            val b = nxeSlot(i.toFloat())
            assertTrue("place $i is further right", b.x > a.x)
            assertTrue("place $i is lower", b.y > a.y)
            assertTrue("place $i is smaller", b.w < a.w)
            // Each still reaches the next: no gap opens in the row.
            assertTrue("place $i touches the one before", b.x <= a.x + a.w)
        }
    }

    @Test fun tilesPassedOrPastTheLastPlaceAreNotSeen() {
        assertEquals(0f, nxeSlot(-1f).alpha, 0f)
        assertEquals(0f, nxeSlot(-7f).alpha, 0f)
        assertEquals(0f, nxeSlot(NXE_VISIBLE.toFloat()).alpha, 0f)
        assertEquals(0f, nxeSlot(60f).alpha, 0f)
        assertTrue(nxeSlot(-1f).x < 0f)
    }

    @Test fun aRowOnTheMoveIsBetweenTwoPlaces() {
        val half = nxeSlot(0.5f)
        assertEquals((nxeSlot(0f).x + nxeSlot(1f).x) / 2f, half.x, 0.01f)
        assertEquals((nxeSlot(0f).w + nxeSlot(1f).w) / 2f, half.w, 0.01f)
    }

    @Test fun theChosenChannelIsAtTheFootAndTheOnesBeforeItAbove() {
        val n = X360Channel.entries.size
        // On home (1), search (0) is the first one up, and settings, before it round the list, the next.
        assertEquals(0f, nxeStepsAbove(1f, 1, n), 0f)
        assertEquals(1f, nxeStepsAbove(1f, 0, n), 0f)
        assertEquals(2f, nxeStepsAbove(1f, n - 1, n), 0f)
        assertEquals(NXE_CHANNEL_SIZE, nxeRow(0f, n).size, 0f)
        for (d in 1 until n - 1) {
            assertTrue(nxeRow(d.toFloat(), n).up > nxeRow(d - 1f, n).up)
            assertTrue(nxeRow(d.toFloat(), n).size < nxeRow(d - 1f, n).size)
        }
    }

    @Test fun everyChannelIsOnTheListAtOnceAndOnlyTheChosenOneIsWhole() {
        val n = X360Channel.entries.size
        for (c in 0 until n) {
            val whole = (0 until n).count { nxeRow(nxeStepsAbove(c.toFloat(), it, n), n).alpha == 1f }
            assertEquals(1, whole)
        }
        // The name below the chosen one comes up from nothing.
        assertEquals(0f, nxeRow(n - 1f + 0.0001f, n).alpha, 0.01f)
    }

    @Test fun theListRollsTheShortWayRound() {
        assertEquals(6f, nxeNearest(5f, 0, 6), 0f)
        assertEquals(-1f, nxeNearest(0f, 5, 6), 0f)
        assertEquals(3f, nxeNearest(2f, 3, 6), 0f)
        assertEquals(13f, nxeNearest(12f, 1, 6), 0f)
        for (from in -14..14) for (c in 0 until 6) {
            val to = nxeNearest(from.toFloat(), c, 6)
            assertTrue(kotlin.math.abs(to - from) <= 3f)
            assertEquals(0f, nxeStepsAbove(to, c, 6), 0f)
        }
    }

    @Test fun aRowEndsWhereItsTilesDo() {
        assertEquals(0, nxeStep(0, -1, 8))
        assertEquals(7, nxeStep(7, 1, 8))
        assertEquals(7, nxeStep(5, 5, 8))
        assertEquals(0, nxeStep(0, 1, 0))
    }

    @Test fun orderingPlacesWhatItNamesAndLosesNothing() {
        val tiles = listOf("a", "g0", "b", "g1", "c").map(::tile)
        assertEquals(listOf("c", "x", "g0", "g1", "a", "b"), nxeOrder(tiles, listOf("c", "x", "g*", "none"), listOf(tile("x"))).map { it.key })
        assertEquals(tiles.map { it.key }.toSet(), nxeOrder(tiles, listOf("b")).map { it.key }.toSet())
        // A key already there is not added again.
        assertEquals(5, nxeOrder(tiles, emptyList(), listOf(tile("a"))).size)
    }

    @Test fun closedBladesStandEitherSideOfTheOpenPage() {
        assertEquals(listOf(0f, 54f, 708f), (0..2).map { nxeBladeLeft(it, 1f, 54f, 600f) })
        assertEquals(listOf(0f, 654f, 708f), (0..2).map { nxeBladeLeft(it, 0f, 54f, 600f) })
        assertEquals(listOf(0f, 54f, 108f), (0..2).map { nxeBladeLeft(it, 2f, 54f, 600f) })
    }

    @Test fun thePictureFitsEveryScreen() {
        for ((w, h) in listOf(832 to 468, 914 to 411, 1024 to 768, 640 to 480, 411 to 914, 600 to 1024)) {
            val m = NxeMetrics.of(w.dp, h.dp)
            assertTrue("the front tile is on a ${w}x$h screen", m.left + m.px(NXE_TILE_W) <= w.dp)
            // The tile, what is written under it and the legend, one over another.
            assertTrue("the legend is clear of the row on ${w}x$h", m.tileTop + m.px(NXE_TILE_H + 40f) <= h.dp - m.legendFoot - m.px(32f))
            assertTrue("five channels fit above the row on ${w}x$h", m.tileTop - m.px(20f + 184f + 20f) >= 0.dp)
        }
    }
}
