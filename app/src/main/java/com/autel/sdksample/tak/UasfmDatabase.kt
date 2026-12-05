package com.autel.sdksample.tak

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction

/**
 * Stores the FAA UAS Facility Map (UASFM) altitude ceilings the pilot has downloaded for their
 * operating area — see [UasfmStore] for the fetch and [UasfmIndex] for the lookup.
 *
 * **Why a separate database from [TerrainDatabase] rather than two more tables in it:** that DB
 * is built with `fallbackToDestructiveMigration()`, so bumping its schema version would silently
 * wipe the pilot's imported DTED regions. UASFM data is independent of terrain data, has its own
 * lifecycle (re-downloaded when the FAA updates, not imported once), and nothing joins across
 * the two — so there's no reason to put the DTED tiles at risk to store it.
 *
 * **Why no multi-region management (unlike DTED):** cells live in a single global grid keyspace
 * ([UasfmIndex]'s 1/120° row/col), so overlapping downloads would merge into the same rows and
 * there'd be no honest way to say which download "owns" a cell when the pilot deletes one. A
 * refcount scheme like the DTED junction table would work, but the coverage question here is
 * simpler than for terrain: the pilot wants ceilings for the area they're flying, and asking for
 * a bigger area is one download away. So this is deliberately a single dataset, replaced wholesale
 * on each download, with one [UasfmMetaEntity] row describing what's currently loaded.
 */
@Entity(tableName = "uasfm_cells", primaryKeys = ["gridRow", "gridCol"])
data class UasfmCellEntity(
    val gridRow: Int,
    val gridCol: Int,
    /** Ceiling in feet AGL, straight from the service's CEILING field (UNIT is always "Feet"). */
    val ceilingFt: Int,
)

/** Single row (id is always 1) describing the currently-loaded dataset. */
@Entity(tableName = "uasfm_meta")
data class UasfmMetaEntity(
    @PrimaryKey val id: Int = 1,
    val areaLabel: String,
    val downloadedAtMs: Long,
    val cellCount: Int,
    /** FAA MAP_EFF effective date(s) across the downloaded cells, pre-formatted for display. */
    val effectiveLabel: String,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
)

/**
 * One FAA airspace polygon: a class area (`kind` = [KIND_CLASS]) or a special air
 * traffic rule segment ([KIND_SEGMENT]). The rings are one text (AirspacePolygon.encode).
 * AirspaceIndex reads them; the rules are in `com.taklite.airspace`.
 */
@Entity(tableName = "uasfm_airspace")
data class UasfmAirspaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    /** A segment: the name to show. A class area: the FAA NAME, for the log only. */
    val name: String,
    /** The FAA CLASS (B, C, D, E). Empty for a segment. */
    val airspaceClass: String,
    /** The FAA LOCAL_TYPE (CLASS_B ... CLASS_E6). Empty for a segment. */
    val localType: String,
    /** The floor: 0 with [lowerCode] SFC, else ft MSL. */
    val lowerFt: Int,
    val lowerCode: String,
    val rings: String,
) {
    companion object {
        const val KIND_CLASS = "CLASS"
        const val KIND_SEGMENT = "SEGMENT"
    }
}

/**
 * Single row (id is always 1): the airspace polygons were downloaded with the grid. NO ROW =
 * the grid data is from before the class data existed, and a place with no grid cell then has
 * no class (never "Class G").
 */
@Entity(tableName = "uasfm_airspace_meta")
data class UasfmAirspaceMetaEntity(
    @PrimaryKey val id: Int = 1,
    val classCount: Int,
    val segmentCount: Int,
)

@Dao
interface UasfmDao {
    // Non-suspend to match TerrainDao's convention (see its note); UasfmStore does its network
    // + DB work on a background thread of its own, so nothing here runs on the main thread
    // except the cheap reads (meta/allCells) that UasfmIndex does at load time.

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertCells(cells: List<UasfmCellEntity>)

    @Query("DELETE FROM uasfm_cells")
    fun deleteAllCells()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setMeta(meta: UasfmMetaEntity)

    @Query("DELETE FROM uasfm_meta")
    fun deleteMeta()

    @Query("SELECT * FROM uasfm_cells")
    fun allCells(): List<UasfmCellEntity>

    @Query("SELECT * FROM uasfm_meta WHERE id = 1")
    fun meta(): UasfmMetaEntity?

    @Query("SELECT COUNT(*) FROM uasfm_cells")
    fun cellCount(): Int

    @Insert
    fun insertAirspace(areas: List<UasfmAirspaceEntity>)

    @Query("DELETE FROM uasfm_airspace")
    fun deleteAllAirspace()

    @Query("SELECT * FROM uasfm_airspace")
    fun allAirspace(): List<UasfmAirspaceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setAirspaceMeta(meta: UasfmAirspaceMetaEntity)

    @Query("DELETE FROM uasfm_airspace_meta")
    fun deleteAirspaceMeta()

    @Query("SELECT * FROM uasfm_airspace_meta WHERE id = 1")
    fun airspaceMeta(): UasfmAirspaceMetaEntity?

    /** Swaps in a freshly downloaded dataset atomically — the old one stays queryable until
     *  this commits, so a crash mid-write can't leave the pilot with a half-replaced set of
     *  ceilings that looks complete. */
    @Transaction
    fun replaceAll(
        cells: List<UasfmCellEntity>,
        meta: UasfmMetaEntity,
        airspace: List<UasfmAirspaceEntity>,
        airspaceMeta: UasfmAirspaceMetaEntity,
    ) {
        // The grid and the airspace polygons are ONE dataset for ONE area: they are replaced
        // together, so the class of a place never comes from a different download than its grid.
        deleteAllAirspace()
        airspace.chunked(100).forEach { insertAirspace(it) }
        setAirspaceMeta(airspaceMeta)
        deleteAllCells()
        // Chunked because SQLite caps host parameters per statement (999 on older Android
        // versions) and a download for a large area is tens of thousands of rows.
        cells.chunked(500).forEach { insertCells(it) }
        setMeta(meta)
    }

    @Transaction
    fun clearAll() {
        deleteAllCells()
        deleteMeta()
        deleteAllAirspace()
        deleteAirspaceMeta()
    }
}

/**
 * **Version 2: bumped deliberately to WIPE existing data, not because the schema changed.**
 * v1 was populated from the stale `FAA_UAS_FacilityMap_Data_V5` layer and contained
 * ceilings years out of date — it reported 0 ft in a grid that has a non-zero ceiling. With
 * `fallbackToDestructiveMigration()` this bump drops those rows, so the app falls back to
 * showing "no FAA data downloaded" and the pilot re-downloads from the corrected source.
 *
 * Wiping is the right call over migrating: there is no way to correct the old rows in place,
 * and an airspace advisory silently serving wrong ceilings is worse than one that admits it has
 * nothing. Bump this again if the source layer ever changes.
 *
 * **Version 3: the airspace polygons, WITH A MIGRATION.** Two new tables and no
 * change to the two old ones, thus [MIGRATION_2_3] keeps the grid that the pilot downloaded.
 * The pilot must download again to get the class data; until then a place with no grid cell
 * shows "No airspace class data" (no `uasfm_airspace_meta` row).
 */
@Database(
    entities = [
        UasfmCellEntity::class, UasfmMetaEntity::class,
        UasfmAirspaceEntity::class, UasfmAirspaceMetaEntity::class,
    ],
    version = 3, exportSchema = false,
)
abstract class UasfmDatabase : RoomDatabase() {
    abstract fun uasfmDao(): UasfmDao

    companion object {
        @Volatile private var instance: UasfmDatabase? = null

        /**
         * ⚠ THE TWO STATEMENTS ARE ROOM'S OWN, copied from the generated `UasfmDatabase_Impl`.
         * Room checks the tables after a migration against that text, and a difference stops
         * the application when the database opens. When an airspace entity changes, copy the
         * new text from the generated file and write a new migration.
         */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `uasfm_airspace` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `name` TEXT NOT NULL, `airspaceClass` TEXT NOT NULL, `localType` TEXT NOT NULL, `lowerFt` INTEGER NOT NULL, `lowerCode` TEXT NOT NULL, `rings` TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `uasfm_airspace_meta` (`id` INTEGER NOT NULL, `classCount` INTEGER NOT NULL, `segmentCount` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            }
        }

        fun get(context: Context): UasfmDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, UasfmDatabase::class.java, "uasfm.db"
            )
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_2_3)
                .fallbackToDestructiveMigration()
                .build().also { instance = it }
        }
    }
}
