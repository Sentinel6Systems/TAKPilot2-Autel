package com.autel.sdksample.tak

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.autel.sdksample.R
import com.taklite.airspace.CeilingBands
import com.taklite.airspace.CeilingBands.Airspace
import com.taklite.airspace.CeilingBands.Band
import com.taklite.airspace.CeilingBands.NoDataReason

/**
 * The two airspace lines of the ENTER FLIGHT card: the FAA ceiling at the aircraft's
 * position, and the Max altitude and RTH altitude against it.
 *
 * The colour rules and the words are in
 * `com.taklite.airspace.CeilingBands`; this file reads the FAA data that the application
 * already has ([UasfmIndex] for the grid, [AirspaceIndex] for the class polygons; no second
 * data path) and paints the views. [airspaceAt] is THE ONE LOOKUP: the flight screen's FAA
 * line uses it too.
 *
 * The lines show the FAA data as it is, with no disclaimer text (design decision).
 */
object AirspaceCard {

    /** The FAA data at a position. A null position = the aircraft has no GPS fix. */
    fun airspaceAt(context: Context, lat: Double?, lon: Double?): Pair<Airspace, NoDataReason> {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) {
            return Airspace.NoData to NoDataReason.NO_POSITION
        }
        val ceiling = UasfmIndex.ceilingFtAt(context, lat, lon)
        // In a grid cell the words have the class and the segment too (one format on each
        // screen). Null with grid data from before the class data.
        if (ceiling != null) {
            return Airspace.Grid(ceiling, AirspaceIndex.at(context, lat, lon)) to NoDataReason.NO_FAA_DATA
        }
        // No grid cell. Outside the area that was downloaded, nothing is known.
        if (!UasfmIndex.isWithinDownloadedArea(context, lat, lon)) {
            return Airspace.NoData to NoDataReason.NO_FAA_DATA
        }
        // Inside the area: the class polygons give the class. Grid data from before the class
        // data existed gives no class. It is never "Class G" by default.
        val result = AirspaceIndex.at(context, lat, lon)
            ?: return Airspace.NoClassData to NoDataReason.NO_FAA_DATA
        return Airspace.NoGrid(result) to NoDataReason.NO_FAA_DATA
    }

    /** The last approach words that flashed, so that one approach flashes one time. */
    private var flashedApproach: String? = null

    /**
     * Paints the flight screen's FAA line inside the downloaded area: the words (the one
     * format of CeilingBands), the colour, and the flash of an approach.
     *
     * THE LINE FOLLOWS THE HEIGHT OF THE AIRCRAFT (design decision). [mslFt] is the
     * height above sea level, or null when it is not known:
     *  - Well below a Class B, C or D shelf, or with no shelf: the class at the surface. With
     *    a height on the line (a grid value, or the Part 107 limit) the line is red when the
     *    aircraft is above it, as before. `No Grid` is red. Else white in a grid cell, the
     *    neutral colour with no grid cell.
     *  - Less than 100 ft below the floor of the shelf: yellow, `Approaching Class B 3000 ft
     *    MSL`. The line flashes three times when the approach starts, then it is steady.
     *  - At or above the floor: the class of the shelf, red.
     */
    fun paintFlightLine(view: TextView, lat: Double, lon: Double, aglFt: Double, mslFt: Double?, approx: String) {
        val context = view.context
        val airspace = airspaceAt(context, lat, lon).first
        val state = CeilingBands.shelfState(mslFt, CeilingBands.shelfOf(airspace), wasApproaching = flashedApproach != null)
        val text = CeilingBands.flightLineText(airspace, approx, state)
        val colorRes = when {
            state == CeilingBands.ShelfState.APPROACHING -> R.color.tp_band_yellow
            state == CeilingBands.ShelfState.INSIDE -> R.color.tp_btn_danger_dialog
            airspace is Airspace.Grid ->
                if (aglFt > airspace.ceilingFt) R.color.tp_btn_danger_dialog else R.color.tp_text_primary
            airspace is Airspace.NoGrid -> when {
                CeilingBands.noGridBand(airspace.result.surface) == Band.RED -> R.color.tp_btn_danger_dialog
                aglFt > CeilingBands.PART_107_FT -> R.color.tp_btn_danger_dialog
                else -> R.color.tp_text_secondary
            }
            else -> R.color.tp_text_secondary
        }
        if (view.text.toString() != text) view.text = text
        view.setTextColor(ContextCompat.getColor(context, colorRes))
        if (state == CeilingBands.ShelfState.APPROACHING) {
            if (flashedApproach != text) {
                flashedApproach = text
                // Three flashes, then steady: the change gets the pilot's eye, and a line that
                // flashes for the whole approach would hide its own words.
                android.animation.ObjectAnimator.ofFloat(view, android.view.View.ALPHA, 1f, 0.15f, 1f).apply {
                    duration = 500
                    repeatCount = 2
                    start()
                }
            }
        } else if (flashedApproach != null) {
            flashedApproach = null
            view.alpha = 1f
        }
    }

    /** Paints the two lines. Each limit has its own colour on the second line. */
    fun render(
        ceilingView: TextView,
        limitsView: TextView,
        airspace: Airspace,
        reason: NoDataReason,
        maxAlt: CeilingBands.Limit,
        rth: CeilingBands.Limit,
    ) {
        val context = ceilingView.context
        ceilingView.text = CeilingBands.ceilingText(airspace, reason)
        val lineColor = color(context, CeilingBands.ceilingBand(airspace))
        ceilingView.setTextColor(lineColor)
        // The border of the box takes the colour of line 1, so that the box itself shows the
        // state from a distance.
        ((ceilingView.parent as? android.view.View)?.background?.mutate()
            as? android.graphics.drawable.GradientDrawable)
            ?.setStroke((2 * context.resources.displayMetrics.density).toInt(), lineColor)

        val line = SpannableStringBuilder()
        fun add(text: String, band: Band) {
            val start = line.length
            line.append(text)
            line.setSpan(ForegroundColorSpan(color(context, band)), start, line.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(CeilingBands.limitText("MAX ALT", maxAlt.ft),
            CeilingBands.limitBand(maxAlt.ft, airspace))
        add("  ·  ", Band.NEUTRAL)
        add(CeilingBands.limitText("RTH", rth.ft),
            CeilingBands.limitBand(rth.ft, airspace))
        limitsView.text = line
    }

    /** The colour token of each band. */
    private fun color(context: Context, band: Band): Int = ContextCompat.getColor(context, when (band) {
        Band.RED -> R.color.tp_state_danger
        Band.ORANGE -> R.color.tp_state_caution
        Band.YELLOW -> R.color.tp_band_yellow
        Band.GREEN -> R.color.tp_state_go
        Band.NEUTRAL -> R.color.tp_text_secondary
    })
}
