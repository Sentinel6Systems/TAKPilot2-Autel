package com.autel.sdksample.tak

import com.taklite.client.tak.CotBuilder

/**
 * When this application removes one of its OWN dropped markers from its own map (design
 * decision). Pure: the caller gives the time.
 *
 * A dropped marker goes to the team with a stale time, [LIFETIME_MS] after the send, and each
 * TAK client removes it then. The application kept its own copy with no time at all, thus the
 * pilot saw a marker that the team no longer had. Now the application's copy has the same end:
 * [LIFETIME_MS] after the last send (a move, a rename, a type change and Re-send are sends), or
 * after the drop for a marker that was never sent.
 *
 * The time comes from `CotBuilder`, which puts it on the wire. One figure, not two.
 */
internal object DropMarkerExpiry {

    /** The life of a marker after a send: the stale time that `CotBuilder` writes. */
    val LIFETIME_MS: Long get() = CotBuilder.markerStaleDurationMs()

    /** The end of a marker that was dropped or sent at [atMs]. */
    fun staleAt(atMs: Long): Long = atMs + LIFETIME_MS

    /**
     * The end of a marker read from storage. A marker saved by a build before this rule has no
     * time ([saved] is 0): its age is not known, thus its time starts now.
     */
    fun onLoad(saved: Long, nowMs: Long): Long = if (saved > 0L) saved else staleAt(nowMs)

    fun isExpired(staleAtMs: Long, nowMs: Long): Boolean = nowMs >= staleAtMs
}
