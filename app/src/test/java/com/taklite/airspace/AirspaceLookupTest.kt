package com.taklite.airspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The airspace class at a position.
 *
 * All shapes and names here are made up. Real airspace comes only from the FAA download.
 */
class AirspaceLookupTest {

    /** A square in degrees, as one ring. */
    private fun square(west: Double, south: Double, east: Double, north: Double) =
        doubleArrayOf(west, south, east, south, east, north, west, north, west, south)

    private fun poly(vararg rings: DoubleArray) = AirspacePolygon(rings.toList())

    private fun area(cls: String, local: String, lower: Int, code: String, vararg rings: DoubleArray) =
        ClassArea(cls, local, lower, code, poly(*rings))

    @Test
    fun `a point is inside a ring and not outside it`() {
        val p = poly(square(10.0, 20.0, 11.0, 21.0))
        assertTrue(p.contains(lat = 20.5, lon = 10.5))
        assertFalse(p.contains(lat = 21.5, lon = 10.5))
        assertFalse(p.contains(lat = 20.5, lon = 9.5))
        // West longitudes and a shape that is not a rectangle.
        val tri = poly(doubleArrayOf(-100.0, 40.0, -99.0, 40.0, -99.5, 41.0, -100.0, 40.0))
        assertTrue(tri.contains(lat = 40.2, lon = -99.5))
        assertFalse(tri.contains(lat = 40.9, lon = -99.9))
    }

    @Test
    fun `a ring in a ring is a hole`() {
        val p = poly(square(0.0, 0.0, 10.0, 10.0), square(4.0, 4.0, 6.0, 6.0))
        assertTrue(p.contains(lat = 1.0, lon = 1.0))
        assertFalse(p.contains(lat = 5.0, lon = 5.0))
    }

    @Test
    fun `the rings go to text and back`() {
        val rings = listOf(square(-100.123456, 40.1, -99.9, 40.3), square(-100.05, 40.15, -100.0, 40.2))
        val back = AirspacePolygon.decode(AirspacePolygon.encode(rings))
        assertEquals(2, back.size)
        assertEquals(rings[0].toList(), back[0].toList())
        assertEquals(rings[1].toList(), back[1].toList())
        assertTrue(AirspacePolygon.decode("not a ring").isEmpty())
        assertTrue(AirspacePolygon.decode("").isEmpty())
    }

    @Test
    fun `no area at a place is class G`() {
        val classes = listOf(area("C", "CLASS_C", 0, "SFC", square(0.0, 0.0, 1.0, 1.0)))
        val r = AirspaceLookup.at(5.0, 5.0, classes, emptyList())
        assertEquals(SurfaceClass.G, r.surface)
        assertNull(r.segment)
        assertNull(r.shelf)
    }

    @Test
    fun `a surface area gives its class and the most restrictive class wins`() {
        val d = area("D", "CLASS_D", 0, "SFC", square(0.0, 0.0, 2.0, 2.0))
        val c = area("C", "CLASS_C", 0, "SFC", square(1.0, 1.0, 3.0, 3.0))
        val b = area("B", "CLASS_B", 0, "SFC", square(1.5, 1.5, 1.8, 1.8))
        val all = listOf(d, c, b)
        assertEquals(SurfaceClass.D, AirspaceLookup.at(0.5, 0.5, all, emptyList()).surface)
        assertEquals(SurfaceClass.C, AirspaceLookup.at(1.2, 1.2, all, emptyList()).surface)
        assertEquals(SurfaceClass.B, AirspaceLookup.at(1.6, 1.6, all, emptyList()).surface)
        // The order of the list does not change the answer.
        assertEquals(SurfaceClass.B, AirspaceLookup.at(1.6, 1.6, all.reversed(), emptyList()).surface)
    }

    @Test
    fun `class E counts at the surface only for E2 E3 and E4`() {
        val box = square(0.0, 0.0, 1.0, 1.0)
        fun at(local: String) = AirspaceLookup.at(0.5, 0.5, listOf(area("E", local, 0, "SFC", box)), emptyList()).surface
        assertEquals(SurfaceClass.E_SURFACE, at("CLASS_E2"))
        assertEquals(SurfaceClass.E_EXTENSION, at("CLASS_E3"))
        assertEquals(SurfaceClass.E_EXTENSION, at("CLASS_E4"))
        assertEquals(SurfaceClass.G, at("CLASS_E5"))
        assertEquals(SurfaceClass.G, at("CLASS_E6"))
        // D is more restrictive than an E surface area, and that is more than an extension.
        val both = listOf(area("E", "CLASS_E4", 0, "SFC", box), area("E", "CLASS_E2", 0, "SFC", box))
        assertEquals(SurfaceClass.E_SURFACE, AirspaceLookup.at(0.5, 0.5, both, emptyList()).surface)
    }

    @Test
    fun `a shelf is not a surface class and the lowest shelf is given`() {
        val box = square(0.0, 0.0, 1.0, 1.0)
        val classes = listOf(
            area("C", "CLASS_C", 3000, "MSL", box),
            area("C", "CLASS_C", 600, "MSL", box),
            area("E", "CLASS_E5", 700, "MSL", box),
        )
        val r = AirspaceLookup.at(0.5, 0.5, classes, emptyList())
        assertEquals(SurfaceClass.G, r.surface)
        assertEquals(AirspaceShelf("C", 600), r.shelf)
        // Under the surface area of the same airspace there is the surface class and the shelf.
        val withSurface = classes + area("D", "CLASS_D", 0, "SFC", box)
        val r2 = AirspaceLookup.at(0.5, 0.5, withSurface, emptyList())
        assertEquals(SurfaceClass.D, r2.surface)
        assertEquals(AirspaceShelf("C", 600), r2.shelf)
    }

    @Test
    fun `the segment that holds the place is given with the class`() {
        val segments = listOf(
            SegmentArea("NORTH SEGMENT", poly(square(0.0, 0.0, 1.0, 1.0))),
            SegmentArea("RIVER SEGMENT", poly(square(2.0, 0.0, 3.0, 1.0))),
        )
        val classes = listOf(area("D", "CLASS_D", 0, "SFC", square(2.0, 0.0, 3.0, 1.0)))
        val a = AirspaceLookup.at(0.5, 0.5, classes, segments)
        assertEquals("NORTH SEGMENT", a.segment)
        assertEquals(SurfaceClass.G, a.surface)
        val b = AirspaceLookup.at(0.5, 2.5, classes, segments)
        assertEquals("RIVER SEGMENT", b.segment)
        assertEquals(SurfaceClass.D, b.surface)
        assertNull(AirspaceLookup.at(5.0, 5.0, classes, segments).segment)
    }

    @Test
    fun `the segment name is the sector and the area name when there is no sector`() {
        assertEquals("NORTH SEGMENT", AirspaceLookup.segmentName(" NORTH SEGMENT ", "EXAMPLE TERMINAL AREA"))
        assertEquals("EXAMPLE TERMINAL AREA", AirspaceLookup.segmentName("", "EXAMPLE TERMINAL AREA"))
        assertEquals("EXAMPLE TERMINAL AREA", AirspaceLookup.segmentName(null, "EXAMPLE TERMINAL AREA"))
        assertEquals("", AirspaceLookup.segmentName(null, null))
    }
}
