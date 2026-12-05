package com.taklite.airspace

/**
 * The airspace class at a position, from the FAA class polygons and the FAA special air
 * traffic rule areas ("segments") that the application downloaded.
 *
 * Pure Kotlin: no Android and no SDK. The application stores the polygons, gives them to
 * [AirspaceLookup.at], and shows the result with the words and colours of [CeilingBands].
 *
 * WHY THIS FILE EXISTS. The FAA facility map grid has no cell at many places. A place with no
 * cell was shown as "Class G". That was a guess: a missing cell does not prove uncontrolled
 * airspace. The class polygons answer the question.
 */

/** The class of the airspace that starts at the surface. */
enum class SurfaceClass(val label: String) {
    B("Class B"),
    C("Class C"),
    D("Class D"),
    /** A Class E surface area (the FAA's E2). An authorisation is necessary, as for B, C, D. */
    E_SURFACE("Class E"),
    /** A Class E surface extension (the FAA's E3 and E4). */
    E_EXTENSION("Class E"),
    /** No controlled airspace starts at the surface here. */
    G("Class G"),
}

/** A Class B, C or D area that starts above the surface, over the position. */
data class AirspaceShelf(val airspaceClass: String, val floorFtMsl: Int)

/** What the polygons say about one position. */
data class AirspaceResult(
    val surface: SurfaceClass,
    /** The name of the special air traffic rule segment that holds the position, or null. */
    val segment: String? = null,
    /** The lowest Class B, C or D shelf over the position, or null. */
    val shelf: AirspaceShelf? = null,
)

/**
 * A polygon in degrees. Each ring is a flat array `lon0, lat0, lon1, lat1, ...`. A point is
 * inside when it is inside an odd number of rings, thus a ring in a ring is a hole.
 */
class AirspacePolygon(val rings: List<DoubleArray>) {
    val west: Double
    val south: Double
    val east: Double
    val north: Double

    init {
        var w = Double.POSITIVE_INFINITY; var s = Double.POSITIVE_INFINITY
        var e = Double.NEGATIVE_INFINITY; var n = Double.NEGATIVE_INFINITY
        for (r in rings) {
            var i = 0
            while (i + 1 < r.size) {
                if (r[i] < w) w = r[i]
                if (r[i] > e) e = r[i]
                if (r[i + 1] < s) s = r[i + 1]
                if (r[i + 1] > n) n = r[i + 1]
                i += 2
            }
        }
        west = w; south = s; east = e; north = n
    }

    fun contains(lat: Double, lon: Double): Boolean {
        if (lon < west || lon > east || lat < south || lat > north) return false
        var inside = false
        for (r in rings) {
            val n = r.size / 2
            if (n < 3) continue
            var j = n - 1
            for (i in 0 until n) {
                val xi = r[2 * i]; val yi = r[2 * i + 1]
                val xj = r[2 * j]; val yj = r[2 * j + 1]
                if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) {
                    inside = !inside
                }
                j = i
            }
        }
        return inside
    }

    companion object {
        /**
         * The rings as one text, for the database: `lon,lat lon,lat;lon,lat ...`, a `;`
         * between rings. Six decimals (about 0.1 m).
         */
        fun encode(rings: List<DoubleArray>): String = rings.joinToString(";") { r ->
            val sb = StringBuilder()
            var i = 0
            while (i + 1 < r.size) {
                if (i > 0) sb.append(' ')
                sb.append(String.format(java.util.Locale.US, "%.6f,%.6f", r[i], r[i + 1]))
                i += 2
            }
            sb.toString()
        }

        /** The opposite of [encode]. A ring that cannot be read is left out. */
        fun decode(text: String): List<DoubleArray> = text.split(';').mapNotNull { ring ->
            val points = ring.trim().split(' ').filter { it.isNotEmpty() }
            val out = DoubleArray(points.size * 2)
            for ((i, p) in points.withIndex()) {
                val c = p.split(',')
                if (c.size != 2) return@mapNotNull null
                out[2 * i] = c[0].toDoubleOrNull() ?: return@mapNotNull null
                out[2 * i + 1] = c[1].toDoubleOrNull() ?: return@mapNotNull null
            }
            if (out.size >= 6) out else null
        }
    }
}

/**
 * One FAA class polygon. [airspaceClass] is the FAA `CLASS` (B, C, D, E); [localType] is the
 * FAA `LOCAL_TYPE` (CLASS_B, CLASS_C, CLASS_D, CLASS_E2 ... CLASS_E6); the floor is the FAA
 * `LOWER_VAL` with `LOWER_CODE` (`SFC` = the surface, else ft MSL).
 */
class ClassArea(
    val airspaceClass: String,
    val localType: String,
    val lowerFt: Int,
    val lowerCode: String,
    val polygon: AirspacePolygon,
) {
    /** True when the area starts at the surface. */
    val atSurface: Boolean get() = lowerCode.equals("SFC", ignoreCase = true) || lowerFt <= 0

    /** The surface class that this area gives, or null when it gives none (E5, E6, a shelf). */
    val surfaceClass: SurfaceClass? get() {
        if (!atSurface) return null
        return when (airspaceClass.uppercase()) {
            "B" -> SurfaceClass.B
            "C" -> SurfaceClass.C
            "D" -> SurfaceClass.D
            "E" -> when (localType.uppercase()) {
                "CLASS_E2" -> SurfaceClass.E_SURFACE
                "CLASS_E3", "CLASS_E4" -> SurfaceClass.E_EXTENSION
                else -> null
            }
            else -> null
        }
    }
}

/** One special air traffic rule segment: the name to show, and its polygon. */
class SegmentArea(val name: String, val polygon: AirspacePolygon)

object AirspaceLookup {

    /**
     * The airspace at a position.
     *  - The surface class: the most restrictive of the surface areas that hold the position
     *    (B, C, D, E surface area, E extension). None = Class G.
     *  - The segment that holds the position, if one does (the first in the list).
     *  - The lowest Class B, C or D shelf over the position, if one is there.
     */
    fun at(lat: Double, lon: Double, classes: List<ClassArea>, segments: List<SegmentArea>): AirspaceResult {
        var surface = SurfaceClass.G
        var shelf: AirspaceShelf? = null
        for (a in classes) {
            if (!a.polygon.contains(lat, lon)) continue
            val s = a.surfaceClass
            if (s != null) {
                // The enum is in the order of restriction: a smaller ordinal is more restrictive.
                if (s.ordinal < surface.ordinal) surface = s
            } else if (!a.atSurface && a.airspaceClass.uppercase() in SHELF_CLASSES) {
                if (shelf == null || a.lowerFt < shelf.floorFtMsl) {
                    shelf = AirspaceShelf(a.airspaceClass.uppercase(), a.lowerFt)
                }
            }
        }
        val segment = segments.firstOrNull { it.polygon.contains(lat, lon) }?.name
        return AirspaceResult(surface, segment, shelf)
    }

    private val SHELF_CLASSES = setOf("B", "C", "D")

    /**
     * The name of a segment to show: the FAA `SECTOR` when it has a value, else the FAA `NAME`.
     */
    fun segmentName(sector: String?, name: String?): String =
        sector?.trim().takeUnless { it.isNullOrEmpty() } ?: name?.trim().orEmpty()
}
