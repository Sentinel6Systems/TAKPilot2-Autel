package com.autel.sdksample.tak

import android.content.Context
import com.taklite.airspace.AirspaceLookup
import com.taklite.airspace.AirspacePolygon
import com.taklite.airspace.AirspaceResult
import com.taklite.airspace.ClassArea
import com.taklite.airspace.SegmentArea
import com.taklite.util.AppLog

/**
 * The FAA airspace polygons in memory, for the lookup of the class at a position.
 * [UasfmStore] downloads them with the grid and [UasfmDatabase] stores them;
 * the rules are in `com.taklite.airspace.AirspaceLookup`.
 *
 * The polygons are few (some tens for one area), thus they are read whole on the first use
 * and after each download ([invalidate]). The last answer is kept: the flight screen asks on
 * each HUD tick, and the aircraft moves little between two ticks.
 */
object AirspaceIndex {
    private const val TAG = "AirspaceIndex"

    private class Loaded(val hasClassData: Boolean, val classes: List<ClassArea>, val segments: List<SegmentArea>)

    @Volatile private var loaded: Loaded? = null
    @Volatile private var last: Triple<Long, Long, AirspaceResult>? = null

    /** Call after a download or a clear. */
    fun invalidate() {
        loaded = null
        last = null
    }

    @Synchronized
    private fun ensureLoaded(context: Context): Loaded {
        loaded?.let { return it }
        val l = try {
            val dao = UasfmDatabase.get(context).uasfmDao()
            val meta = dao.airspaceMeta()
            if (meta == null) {
                Loaded(false, emptyList(), emptyList())
            } else {
                val classes = ArrayList<ClassArea>()
                val segments = ArrayList<SegmentArea>()
                for (e in dao.allAirspace()) {
                    val rings = AirspacePolygon.decode(e.rings)
                    if (rings.isEmpty()) continue
                    val polygon = AirspacePolygon(rings)
                    if (e.kind == UasfmAirspaceEntity.KIND_SEGMENT) segments.add(SegmentArea(e.name, polygon))
                    else classes.add(ClassArea(e.airspaceClass, e.localType, e.lowerFt, e.lowerCode, polygon))
                }
                AppLog.i(TAG, "airspace loaded: ${classes.size} class area(s), ${segments.size} segment(s)")
                Loaded(true, classes, segments)
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "airspace load failed: ${t.message}")
            Loaded(false, emptyList(), emptyList())
        }
        loaded = l
        return l
    }

    /** True when the stored FAA data has the airspace polygons. False = grid data only. */
    fun hasClassData(context: Context): Boolean = (loaded ?: ensureLoaded(context)).hasClassData

    /**
     * The airspace at a position, or null when the stored data has no airspace polygons.
     * Ask only for a position inside the downloaded area: outside it, no polygon is not
     * Class G.
     */
    fun at(context: Context, lat: Double, lon: Double): AirspaceResult? {
        val l = loaded ?: ensureLoaded(context)
        if (!l.hasClassData) return null
        // About 11 m: the same answer for the same place, with no polygon work.
        val latKey = Math.round(lat * 10_000)
        val lonKey = Math.round(lon * 10_000)
        last?.let { if (it.first == latKey && it.second == lonKey) return it.third }
        val r = AirspaceLookup.at(lat, lon, l.classes, l.segments)
        last = Triple(latKey, lonKey, r)
        return r
    }
}
