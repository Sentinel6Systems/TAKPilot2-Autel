package com.taklite.airspace

/**
 * The words and the colour rules of the airspace lines: the FAA ceiling at the aircraft's position, or the airspace class
 * where the FAA grid has no cell, and the Max altitude and RTH altitude limits against it.
 * The ENTER FLIGHT card and the flight screen take their words from here ([label], the one
 * format `Class - SEG - Grid`), and from nowhere else.
 *
 * Pure Kotlin: no Android and no SDK. The application reads the FAA grid, gives this file the
 * result as an [Airspace], and paints the [Band] with its own colour tokens.
 *
 * THE LINES SHOW THE FAA DATA AS IT IS (design decision): the FAA is the source, and the
 * application adds no disclaimer text to it.
 */
object CeilingBands {

    /** A colour band. The application gives each band a colour token. */
    enum class Band { RED, ORANGE, YELLOW, GREEN, NEUTRAL }

    /** What the FAA data says about one position. */
    sealed class Airspace {
        /**
         * The FAA facility map has a grid cell here, with this ceiling in ft AGL. [result] is
         * the class and the segment at the place, or null when the controller has no airspace
         * class data.
         */
        data class Grid(val ceilingFt: Int, val result: AirspaceResult? = null) : Airspace()

        /**
         * FAA data is loaded for this area, there is no grid cell here, and the airspace
         * class data gives [result] (AirspaceLookup).
         */
        data class NoGrid(val result: AirspaceResult) : Airspace()

        /**
         * There is no grid cell here, and the controller has FAA grid data from before the
         * airspace class data existed. ⚠ NEVER "Class G": a missing cell proves nothing.
         */
        object NoClassData : Airspace()

        /** No FAA data for this position, or no position. NEVER green. */
        object NoData : Airspace()
    }

    const val RED_MAX_FT = 50
    const val ORANGE_MAX_FT = 150
    const val YELLOW_MAX_FT = 250

    /**
     * The band of an FAA grid ceiling: red at 50 ft or less (0 included), orange from 51 to
     * 150, yellow from 151 to 250, green at 251 and above.
     */
    fun ceilingBand(ceilingFt: Int): Band = when {
        ceilingFt <= RED_MAX_FT -> Band.RED
        ceilingFt <= ORANGE_MAX_FT -> Band.ORANGE
        ceilingFt <= YELLOW_MAX_FT -> Band.YELLOW
        else -> Band.GREEN
    }

    /**
     * The band of a place with no grid cell, for the line and for the two limits.
     *  - Class G: green (design decision).
     *  - Class B, C, D or an E surface area: red. An authorisation is necessary there and the
     *    FAA gives no grid value.
     *  - A Class E surface extension: neutral.
     */
    fun noGridBand(surface: SurfaceClass): Band = when (surface) {
        SurfaceClass.G -> Band.GREEN
        SurfaceClass.B, SurfaceClass.C, SurfaceClass.D, SurfaceClass.E_SURFACE -> Band.RED
        SurfaceClass.E_EXTENSION -> Band.NEUTRAL
    }

    /** The band of the airspace line. */
    fun ceilingBand(airspace: Airspace): Band = when (airspace) {
        is Airspace.Grid -> ceilingBand(airspace.ceilingFt)
        is Airspace.NoGrid -> noGridBand(airspace.result.surface)
        Airspace.NoClassData, Airspace.NoData -> Band.NEUTRAL
    }

    /**
     * The band of a Max altitude or an RTH altitude ([limitFt], null = not known). Green when
     * the limit is less than or equal to the grid ceiling. [noGridBand] with no grid. Red when the
     * limit is above the grid ceiling. Neutral with no FAA data or no limit: never green
     * without data.
     */
    fun limitBand(limitFt: Int?, airspace: Airspace): Band = when {
        limitFt == null -> Band.NEUTRAL
        airspace is Airspace.Grid -> if (limitFt <= airspace.ceilingFt) Band.GREEN else Band.RED
        airspace is Airspace.NoGrid -> noGridBand(airspace.result.surface)
        else -> Band.NEUTRAL
    }

    /** One limit as the card shows it, in ft. Null = the aircraft did not report it. */
    data class Limit(val ft: Int?)

    private const val M_PER_FT = 0.3048

    /**
     * The limit to show, from the aircraft's answer in metres ([aircraftM]).
     *
     * ONLY WHAT THE AIRCRAFT REPORTS (design decision). With no answer the limit is not
     * known, and the card shows a dash. The saved Pre-Flight value is never shown in its
     * place: it is what the pilot asked for, not what the aircraft holds.
     *
     * [savedFt] has one use, the unit. The aircraft holds whole metres: a saved 150 ft goes
     * to the aircraft as 46 m, and 46 m is 151 ft, which must not show red against a 150 ft
     * ceiling. Thus, when the aircraft's answer is the saved value to the nearest metre, the
     * answer is shown as that number of ft. An answer that is a different value is shown as
     * it is.
     */
    fun shownLimit(aircraftM: Double?, savedFt: Int?): Limit {
        if (aircraftM == null) return Limit(null)
        if (savedFt != null && Math.abs(aircraftM - savedFt * M_PER_FT) <= 0.5001) return Limit(savedFt)
        return Limit(Math.round(aircraftM / M_PER_FT).toInt())
    }

    /** Why the ceiling is not known, for [ceilingText]. */
    enum class NoDataReason { NO_POSITION, NO_FAA_DATA }

    const val NO_CLASS_DATA_TEXT = "No airspace class data. Download the FAA data again."

    /** The height limit of Part 107, in ft AGL: the limit where the FAA grid gives no value. */
    const val PART_107_FT = 400

    /**
     * THE ONE FORMAT OF THE AIRSPACE WORDS, on each screen (design decision):
     *
     *     Class - SEG - Grid
     *
     *  1. `Class <X>`: the class of the airspace at the place.
     *  2. `SEG`: only when the place is in a special air traffic rule segment. The name of
     *     the segment is not shown (with it the line was too long).
     *  3. The height: the FAA grid value, `200 ft AGL`. Where the grid has no cell: the
     *     Part 107 limit, `400 ft AGL`; or `No Grid` in Class B, C, D or a Class E surface
     *     area, where an authorisation is necessary and the FAA gives no value.
     *
     * `Class D - SEG - 200 ft AGL` · `Class C - 100 ft AGL` · `Class G - 400 ft AGL` ·
     * `Class G - SEG - 400 ft AGL` · `Class B - SEG - No Grid`
     *
     * [approx] is the flight screen's `~` after a height above ground that is not
     * terrain-corrected. With grid data and no class data the words are `FAA 200 ft AGL`.
     */
    fun label(airspace: Airspace, approx: String = ""): String = when (airspace) {
        is Airspace.Grid -> {
            val r = airspace.result
            if (r == null) "FAA ${airspace.ceilingFt} ft AGL$approx"
            else parts(r, "${airspace.ceilingFt} ft AGL$approx")
        }
        is Airspace.NoGrid -> parts(
            airspace.result,
            if (noGridBand(airspace.result.surface) == Band.RED) "No Grid" else "$PART_107_FT ft AGL$approx",
        )
        Airspace.NoClassData -> "FAA — No Class Data"
        Airspace.NoData -> "FAA — No Data Here"
    }

    private fun parts(r: AirspaceResult, height: String): String {
        val out = ArrayList<String>()
        out.add(r.surface.label)
        if (!r.segment.isNullOrBlank()) out.add("SEG")
        out.add(height)
        return out.joinToString(" - ")
    }

    // ---- The height of the aircraft and a shelf over it ----
    //
    // Controlled airspace does not always start at the surface. A Class B, C or D shelf starts
    // at a height in ft MSL, and below it the airspace is a different class. The flight
    // screen knows the height of the aircraft, thus its line follows it. The ENTER FLIGHT
    // card does not: the aircraft is on the ground there.

    /** The aircraft is "approaching" a shelf from this distance below its floor, in ft. */
    const val SHELF_APPROACH_FT = 100

    /** More distance to end the approach than to start it, so that the line does not flicker. */
    const val SHELF_APPROACH_END_FT = 130

    enum class ShelfState {
        /** No shelf over the place, or the aircraft is well below it, or its height is not known. */
        CLEAR,
        /** The aircraft is less than [SHELF_APPROACH_FT] below the floor of the shelf. */
        APPROACHING,
        /** The aircraft is at or above the floor of the shelf: it is in that airspace. */
        INSIDE,
    }

    /**
     * Where the aircraft is against the lowest shelf over its position. [aircraftMslFt] null =
     * the height above sea level is not known, and the state is then [ShelfState.CLEAR] (the
     * line shows the class at the surface, as the card does). [wasApproaching] = the last
     * state was APPROACHING: the approach then ends only [SHELF_APPROACH_END_FT] below the floor.
     */
    fun shelfState(aircraftMslFt: Double?, shelf: AirspaceShelf?, wasApproaching: Boolean = false): ShelfState {
        if (aircraftMslFt == null || shelf == null) return ShelfState.CLEAR
        val below = shelf.floorFtMsl - aircraftMslFt
        return when {
            below <= 0 -> ShelfState.INSIDE
            below < (if (wasApproaching) SHELF_APPROACH_END_FT else SHELF_APPROACH_FT) -> ShelfState.APPROACHING
            else -> ShelfState.CLEAR
        }
    }

    /** The shelf over the place of [airspace], or null. */
    fun shelfOf(airspace: Airspace): AirspaceShelf? = when (airspace) {
        is Airspace.Grid -> airspace.result?.shelf
        is Airspace.NoGrid -> airspace.result.shelf
        else -> null
    }

    /** The words of the line while the aircraft approaches a shelf: the class and its floor. */
    fun approachText(shelf: AirspaceShelf): String =
        "Approaching Class ${shelf.airspaceClass} ${shelf.floorFtMsl} ft MSL"

    /**
     * The flight screen's FAA line. It is [label], with the height of the aircraft:
     *  - [ShelfState.APPROACHING]: [approachText].
     *  - [ShelfState.INSIDE]: the one format with the class of the shelf. The height is the
     *    grid value when the place has a grid cell, else `No Grid`.
     */
    fun flightLineText(airspace: Airspace, approx: String = "", state: ShelfState = ShelfState.CLEAR): String {
        val shelf = shelfOf(airspace) ?: return label(airspace, approx)
        return when (state) {
            ShelfState.CLEAR -> label(airspace, approx)
            ShelfState.APPROACHING -> approachText(shelf)
            ShelfState.INSIDE -> {
                val out = ArrayList<String>()
                out.add("Class ${shelf.airspaceClass}")
                val segment = (airspace as? Airspace.Grid)?.result?.segment ?: (airspace as? Airspace.NoGrid)?.result?.segment
                if (!segment.isNullOrBlank()) out.add("SEG")
                out.add(if (airspace is Airspace.Grid) "${airspace.ceilingFt} ft AGL$approx" else "No Grid")
                out.joinToString(" - ")
            }
        }
    }

    /**
     * The airspace line on the ENTER FLIGHT card: `CURRENT AIRSPACE:` and [label]. A class
     * alone does not say what it is the class of (design decision).
     */
    fun ceilingText(airspace: Airspace, reason: NoDataReason = NoDataReason.NO_FAA_DATA): String =
        when (airspace) {
            is Airspace.Grid, is Airspace.NoGrid -> "CURRENT AIRSPACE: ${label(airspace)}"
            // Short, for one line in the box. The full sentence is in Pre-Flight Setup.
            Airspace.NoClassData -> "No Class Data: Download FAA Data Again"
            Airspace.NoData ->
                if (reason == NoDataReason.NO_POSITION) "CURRENT AIRSPACE: Waiting for Aircraft GPS"
                else "CURRENT AIRSPACE: No FAA Data Here"
        }

    /** The text of one limit: `MAX ALT 200 ft`, or `RTH —` when the aircraft did not report it. */
    fun limitText(label: String, limitFt: Int?): String =
        if (limitFt == null) "$label —" else "$label $limitFt ft"
}
