package com.taklite.airspace

import com.taklite.airspace.CeilingBands.Airspace
import com.taklite.airspace.CeilingBands.Band
import com.taklite.airspace.CeilingBands.NoDataReason
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The colour rules of the airspace lines on the ENTER FLIGHT card (design decision).
 */
class CeilingBandsTest {

    @Test
    fun `the ceiling is red to 50 orange to 150 yellow to 250 and green above`() {
        assertEquals(Band.RED, CeilingBands.ceilingBand(0))
        assertEquals(Band.RED, CeilingBands.ceilingBand(50))
        assertEquals(Band.ORANGE, CeilingBands.ceilingBand(51))
        assertEquals(Band.ORANGE, CeilingBands.ceilingBand(150))
        assertEquals(Band.YELLOW, CeilingBands.ceilingBand(151))
        assertEquals(Band.YELLOW, CeilingBands.ceilingBand(250))
        assertEquals(Band.GREEN, CeilingBands.ceilingBand(251))
        assertEquals(Band.GREEN, CeilingBands.ceilingBand(400))
    }

    private fun noGrid(surface: SurfaceClass, segment: String? = null, shelf: AirspaceShelf? = null) =
        Airspace.NoGrid(AirspaceResult(surface, segment, shelf))

    @Test
    fun `with no grid the line is green in class G red where an authorisation is necessary and neutral in an E extension`() {
        assertEquals(Band.ORANGE, CeilingBands.ceilingBand(Airspace.Grid(100)))
        assertEquals(Band.GREEN, CeilingBands.ceilingBand(noGrid(SurfaceClass.G)))
        assertEquals(Band.GREEN, CeilingBands.ceilingBand(noGrid(SurfaceClass.G, segment = "NORTH SEGMENT")))
        for (c in listOf(SurfaceClass.B, SurfaceClass.C, SurfaceClass.D, SurfaceClass.E_SURFACE)) {
            assertEquals(Band.RED, CeilingBands.ceilingBand(noGrid(c)))
            assertEquals(Band.RED, CeilingBands.limitBand(100, noGrid(c)))
        }
        assertEquals(Band.NEUTRAL, CeilingBands.ceilingBand(noGrid(SurfaceClass.E_EXTENSION)))
        assertEquals(Band.NEUTRAL, CeilingBands.limitBand(100, noGrid(SurfaceClass.E_EXTENSION)))
        assertEquals(Band.NEUTRAL, CeilingBands.ceilingBand(Airspace.NoData))
    }

    @Test
    fun `old grid data with no class data is never class G and never green`() {
        assertEquals(Band.NEUTRAL, CeilingBands.ceilingBand(Airspace.NoClassData))
        assertEquals(Band.NEUTRAL, CeilingBands.limitBand(100, Airspace.NoClassData))
        assertEquals("No Class Data: Download FAA Data Again", CeilingBands.ceilingText(Airspace.NoClassData))
        assertEquals("No airspace class data. Download the FAA data again.", CeilingBands.NO_CLASS_DATA_TEXT)
    }

    private fun grid(ft: Int, surface: SurfaceClass, segment: String? = null) =
        Airspace.Grid(ft, AirspaceResult(surface, segment))

    @Test
    fun `the one format is class then SEG then the grid height`() {
        // In a grid cell: the class, SEG in a segment, the grid value.
        assertEquals("Class D - SEG - 200 ft AGL", CeilingBands.label(grid(200, SurfaceClass.D, "NORTH SEGMENT")))
        assertEquals("Class C - 100 ft AGL", CeilingBands.label(grid(100, SurfaceClass.C)))
        assertEquals("Class B - 0 ft AGL", CeilingBands.label(grid(0, SurfaceClass.B)))
        // No grid cell: the Part 107 limit.
        assertEquals("Class G - 400 ft AGL", CeilingBands.label(noGrid(SurfaceClass.G)))
        assertEquals("Class G - SEG - 400 ft AGL", CeilingBands.label(noGrid(SurfaceClass.G, "NORTH SEGMENT")))
        assertEquals("Class E - 400 ft AGL", CeilingBands.label(noGrid(SurfaceClass.E_EXTENSION)))
        // No grid cell where an authorisation is necessary: no height.
        assertEquals("Class B - SEG - No Grid", CeilingBands.label(noGrid(SurfaceClass.B, "NORTH SEGMENT")))
        assertEquals("Class D - No Grid", CeilingBands.label(noGrid(SurfaceClass.D)))
        assertEquals("Class E - No Grid", CeilingBands.label(noGrid(SurfaceClass.E_SURFACE)))
        // The name of the segment and a shelf are not in the words.
        assertEquals(
            "Class G - SEG - 400 ft AGL",
            CeilingBands.label(Airspace.NoGrid(AirspaceResult(SurfaceClass.G, "A VERY LONG SEGMENT NAME", AirspaceShelf("C", 600)))),
        )
    }

    @Test
    fun `the flight screen line is the one format with the mark of an uncorrected height`() {
        assertEquals("Class G - 400 ft AGL~", CeilingBands.flightLineText(noGrid(SurfaceClass.G), "~"))
        assertEquals("Class D - 200 ft AGL~", CeilingBands.flightLineText(grid(200, SurfaceClass.D), "~"))
        assertEquals("Class D - No Grid", CeilingBands.flightLineText(noGrid(SurfaceClass.D), "~"))
        // Grid data from before the class data: the grid value alone, as before.
        assertEquals("FAA 200 ft AGL~", CeilingBands.flightLineText(Airspace.Grid(200), "~"))
        assertEquals("FAA — No Class Data", CeilingBands.flightLineText(Airspace.NoClassData))
    }

    private val shelf = AirspaceShelf("B", 3000)

    @Test
    fun `the aircraft is clear of a shelf then approaching it then inside it`() {
        assertEquals(CeilingBands.ShelfState.CLEAR, CeilingBands.shelfState(2899.0, shelf))
        assertEquals(CeilingBands.ShelfState.CLEAR, CeilingBands.shelfState(2900.0, shelf))
        assertEquals(CeilingBands.ShelfState.APPROACHING, CeilingBands.shelfState(2901.0, shelf))
        assertEquals(CeilingBands.ShelfState.APPROACHING, CeilingBands.shelfState(2999.0, shelf))
        assertEquals(CeilingBands.ShelfState.INSIDE, CeilingBands.shelfState(3000.0, shelf))
        assertEquals(CeilingBands.ShelfState.INSIDE, CeilingBands.shelfState(3600.0, shelf))
        // No shelf, or no height above sea level: the surface class stays on the line.
        assertEquals(CeilingBands.ShelfState.CLEAR, CeilingBands.shelfState(3100.0, null))
        assertEquals(CeilingBands.ShelfState.CLEAR, CeilingBands.shelfState(null, shelf))
    }

    @Test
    fun `an approach ends lower than it starts so the line does not flicker`() {
        // 110 ft below the floor: not an approach yet, but still one after it started.
        assertEquals(CeilingBands.ShelfState.CLEAR, CeilingBands.shelfState(2890.0, shelf))
        assertEquals(CeilingBands.ShelfState.APPROACHING, CeilingBands.shelfState(2890.0, shelf, wasApproaching = true))
        assertEquals(CeilingBands.ShelfState.CLEAR, CeilingBands.shelfState(2870.0, shelf, wasApproaching = true))
    }

    @Test
    fun `the flight screen line follows the height of the aircraft under a shelf`() {
        val under = Airspace.NoGrid(AirspaceResult(SurfaceClass.G, "NORTH SEGMENT", shelf))
        assertEquals("Class G - SEG - 400 ft AGL", CeilingBands.flightLineText(under, "", CeilingBands.ShelfState.CLEAR))
        assertEquals(
            "Approaching Class B 3000 ft MSL",
            CeilingBands.flightLineText(under, "", CeilingBands.ShelfState.APPROACHING),
        )
        assertEquals("Class B - SEG - No Grid", CeilingBands.flightLineText(under, "", CeilingBands.ShelfState.INSIDE))
        // In a grid cell the grid value stays on the line.
        val gridUnder = Airspace.Grid(200, AirspaceResult(SurfaceClass.D, null, AirspaceShelf("C", 900)))
        assertEquals("Class C - 200 ft AGL~", CeilingBands.flightLineText(gridUnder, "~", CeilingBands.ShelfState.INSIDE))
        // With no shelf the state changes nothing.
        assertEquals(
            "Class G - 400 ft AGL",
            CeilingBands.flightLineText(noGrid(SurfaceClass.G), "", CeilingBands.ShelfState.INSIDE),
        )
    }

    @Test
    fun `a grid value keeps its band and its limits rule when the class is known`() {
        assertEquals(Band.ORANGE, CeilingBands.ceilingBand(grid(100, SurfaceClass.D)))
        assertEquals(Band.GREEN, CeilingBands.limitBand(100, grid(100, SurfaceClass.D)))
        assertEquals(Band.RED, CeilingBands.limitBand(101, grid(100, SurfaceClass.D)))
    }

    @Test
    fun `a limit is green at or below the grid ceiling and red above it`() {
        val grid = Airspace.Grid(200)
        assertEquals(Band.GREEN, CeilingBands.limitBand(150, grid))
        assertEquals(Band.GREEN, CeilingBands.limitBand(200, grid))
        assertEquals(Band.RED, CeilingBands.limitBand(201, grid))
        // A grid of 0 ft: each limit above 0 is red.
        assertEquals(Band.RED, CeilingBands.limitBand(50, Airspace.Grid(0)))
        assertEquals(Band.GREEN, CeilingBands.limitBand(0, Airspace.Grid(0)))
    }

    @Test
    fun `a limit is green in class G`() {
        assertEquals(Band.GREEN, CeilingBands.limitBand(400, noGrid(SurfaceClass.G)))
        assertEquals(Band.GREEN, CeilingBands.limitBand(1640, noGrid(SurfaceClass.G)))
    }

    @Test
    fun `a limit is never green with no FAA data or with no value`() {
        assertEquals(Band.NEUTRAL, CeilingBands.limitBand(100, Airspace.NoData))
        assertEquals(Band.NEUTRAL, CeilingBands.limitBand(null, Airspace.Grid(400)))
        assertEquals(Band.NEUTRAL, CeilingBands.limitBand(null, noGrid(SurfaceClass.G)))
    }

    @Test
    fun `the aircraft value in whole metres shows as the saved feet when they are the same limit`() {
        // 150 ft is sent as 46 m; 46 m is 151 ft. The card shows 150 ft.
        assertEquals(CeilingBands.Limit(150), CeilingBands.shownLimit(46.0, 150))
        assertEquals(CeilingBands.Limit(200), CeilingBands.shownLimit(61.0, 200))
        // The aircraft holds a different limit: its own value is shown.
        assertEquals(CeilingBands.Limit(394), CeilingBands.shownLimit(120.0, 200))
        assertEquals(CeilingBands.Limit(98), CeilingBands.shownLimit(30.0, null))
    }

    @Test
    fun `a limit that the aircraft did not report is not known and the saved value is never shown`() {
        assertEquals(CeilingBands.Limit(null), CeilingBands.shownLimit(null, 200))
        assertEquals(CeilingBands.Limit(null), CeilingBands.shownLimit(null, null))
        assertEquals("MAX ALT —", CeilingBands.limitText("MAX ALT", CeilingBands.shownLimit(null, 200).ft))
    }

    @Test
    fun `the texts of the two lines`() {
        assertEquals("CURRENT AIRSPACE: Class D - SEG - 200 ft AGL", CeilingBands.ceilingText(grid(200, SurfaceClass.D, "NORTH SEGMENT")))
        assertEquals("CURRENT AIRSPACE: FAA 200 ft AGL", CeilingBands.ceilingText(Airspace.Grid(200)))
        assertEquals("CURRENT AIRSPACE: Class G - 400 ft AGL", CeilingBands.ceilingText(noGrid(SurfaceClass.G)))
        assertEquals("CURRENT AIRSPACE: Class D - No Grid", CeilingBands.ceilingText(noGrid(SurfaceClass.D)))
        assertEquals("CURRENT AIRSPACE: No FAA Data Here", CeilingBands.ceilingText(Airspace.NoData))
        assertEquals(
            "CURRENT AIRSPACE: Waiting for Aircraft GPS",
            CeilingBands.ceilingText(Airspace.NoData, NoDataReason.NO_POSITION),
        )
        assertEquals("MAX ALT 200 ft", CeilingBands.limitText("MAX ALT", 200))
        assertEquals("RTH —", CeilingBands.limitText("RTH", null))
    }
}
