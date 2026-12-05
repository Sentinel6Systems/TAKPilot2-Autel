package com.taklite.flightlog

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.taklite.util.AppLog
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Writes the flight log files to `Downloads/TAKPilot2/flightLog/`. The file part of the flight
 * log; the format and the rules are in FlightLogCsv.kt.
 *
 * ONE OPEN STREAM FOR EACH FILE. The stream is opened when the flight starts, buffered,
 * flushed each [FLUSH_INTERVAL_MS], and closed when the flight ends. This is the AppLog
 * pattern. Do not open the file for each row: on Android 10 each open is a call to the system
 * media scanner, and one open for each line costs too much CPU.
 *
 * A FILE IS COMPLETE ONLY WHEN ITS FLIGHT CLOSED IT. The open file has a `.part` name and gets
 * its `.csv` name in [close]. Thus an uploader (ours, or the AirData
 * application) never takes a file that is not complete. [recoverParts] gives a `.part` file
 * that a crash left its `.csv` name at the next start; its rows are complete lines, thus it is
 * a valid CSV.
 *
 * THE FILE STATE LIST. The preferences file [STATE_PREFS] holds one entry for each complete
 * file: name to [STATE_NEW]. The upload (FlightLogUploader.kt) changes the entry to
 * [STATE_UPLOADED], and the pilot's "do not upload" changes it to [STATE_SKIPPED]. A failed
 * upload is not a state: the file stays [STATE_NEW]. The folder limit deletes uploaded files
 * first.
 *
 * API 29 and later: MediaStore Downloads, no storage permission necessary. Below API 29 (an
 * Android 7 controller): a direct file in the public Downloads folder.
 *
 * Not thread-safe. FlightLog calls all functions from its own thread. A failure here is
 * logged and never thrown: the record must not stop the flight application. The exception is
 * the upload's part of the companion ([completeFiles], [openForRead], [setState]): these
 * functions keep no state and are safe from a second thread.
 */
class FlightLogFileSink(context: Context) : FlightLogSink {

    companion object {
        private const val TAG = "FlightLog"

        /**
         * The folder below Downloads. THE ONE PLACE that names it. The automatic upload sends
         * the files from here.
         */
        const val SUBFOLDER = "TAKPilot2/flightLog"

        /** The folder limit. About 9 MB for each flight hour at 10 rows each second. */
        const val FOLDER_MAX_BYTES = 300L * 1024 * 1024

        const val FLUSH_INTERVAL_MS = 1000L

        const val STATE_PREFS = "flightlog_files"
        const val STATE_NEW = "NEW"
        const val STATE_UPLOADED = "UPLOADED"
        /** The pilot took the file out of the upload queue ("Do not upload"). */
        const val STATE_SKIPPED = "SKIPPED"

        private const val BUFFER_BYTES = 32 * 1024

        private val RELATIVE_PATH = "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER"

        private fun useMediaStore() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        // ---- For the upload. Safe from a second thread. ----

        /** The complete (`.csv`) files of the folder, oldest first. No `.part` file. */
        fun completeFiles(context: Context): List<FlightLogStoredFile> = try {
            if (useMediaStore()) {
                listMediaStore(context).filter { FlightLogCsv.isFinalName(it.name) }.map {
                    FlightLogStoredFile(it.name, it.size,
                        ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it.id), null)
                }
            } else {
                legacyDir().listFiles().orEmpty().filter { FlightLogCsv.isFinalName(it.name) }
                    .sortedBy { it.lastModified() }.map { FlightLogStoredFile(it.name, it.length(), null, it) }
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "flight log list failed: ${t.message}")
            emptyList()
        }

        /**
         * Opens a complete file for the upload. The length is read from the open file, not
         * from the media list: the request header must have the real length.
         */
        fun openForRead(context: Context, f: FlightLogStoredFile): FlightLogUploadSource? = try {
            if (f.uri != null) {
                val pfd = context.contentResolver.openFileDescriptor(f.uri, "r")
                pfd?.let { FlightLogUploadSource(ParcelFileDescriptor.AutoCloseInputStream(it), it.statSize) }
            } else {
                f.file?.let { FlightLogUploadSource(FileInputStream(it), it.length()) }
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "could not open ${f.name} for the upload: ${t.message}")
            null
        }

        /** The state of each file that has one: name to `NEW`, `UPLOADED` or `SKIPPED`. */
        fun states(context: Context): Map<String, String> =
            context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).all
                .mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

        fun setState(context: Context, name: String, state: String) {
            context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).edit().putString(name, state).apply()
        }

        private class Entry(val id: Long, val name: String, val size: Long)

        /** The files of the flight log folder that this application made, oldest first. */
        private fun listMediaStore(context: Context): List<Entry> {
            val out = ArrayList<Entry>()
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE),
                // The path with its last "/": "TAKPilot2/flightLog" only, not a folder with a
                // longer name.
                "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf("$RELATIVE_PATH/%"),
                "${MediaStore.Downloads.DATE_ADDED} ASC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                while (c.moveToNext()) out.add(Entry(c.getLong(idCol), c.getString(nameCol) ?: "", c.getLong(sizeCol)))
            }
            return out
        }

        private fun legacyDir(): File {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                SUBFOLDER,
            )
            if (!dir.exists()) dir.mkdirs()
            return dir
        }
    }

    private val appContext: Context = context.applicationContext
    private val state = appContext.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)

    private var stream: OutputStream? = null
    private var openName: String? = null          // the final name of the open file
    private var openUri: Uri? = null              // API 29+
    private var openFile: File? = null            // below API 29
    private var lastFlushMs = 0L

    private val relativePath = RELATIVE_PATH

    private fun listMediaStore() = listMediaStore(appContext)

    override fun open(fileName: String, headerLine: String): Boolean {
        closeStream()
        return try {
            enforceFolderCap()
            val part = FlightLogCsv.partName(fileName)
            val out: OutputStream
            if (useMediaStore()) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, part)
                    // "application/octet-stream" has no extension that MediaProvider adds to
                    // the name, thus the name stays as given (the AppLog rule).
                    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                }
                val resolver = appContext.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                out = resolver.openOutputStream(uri, "wa") ?: return false
                openUri = uri
            } else {
                val f = File(legacyDir(), part)
                out = FileOutputStream(f, true)
                openFile = f
            }
            stream = BufferedOutputStream(out, BUFFER_BYTES)
            openName = fileName
            lastFlushMs = System.currentTimeMillis()
            write(headerLine)
            if (stream == null) return false
            AppLog.i(TAG, "flight log started: $fileName")
            true
        } catch (t: Throwable) {
            AppLog.w(TAG, "could not make $fileName: ${t.message}")
            closeStream()
            false
        }
    }

    override fun write(line: String) {
        val out = stream ?: return
        try {
            out.write(line.toByteArray())
        } catch (t: Throwable) {
            // A stream that failed is dropped. The rows written before the failure stay.
            AppLog.w(TAG, "flight log write failed: ${t.message}")
            closeStream()
        }
    }

    /** Sends the buffer to the file when [FLUSH_INTERVAL_MS] passed. Call it on each tick. */
    fun flushIfDue(nowMs: Long) {
        val out = stream ?: return
        if (nowMs - lastFlushMs < FLUSH_INTERVAL_MS) return
        lastFlushMs = nowMs
        try {
            out.flush()
        } catch (t: Throwable) {
            AppLog.w(TAG, "flight log flush failed: ${t.message}")
            closeStream()
        }
    }

    override fun close() {
        val name = openName
        val uri = openUri
        val file = openFile
        closeStream()
        if (name == null) return
        val done = if (uri != null) renameMediaStore(uri, name) else file?.let { renameLegacy(it, name) } ?: false
        if (done) {
            state.edit().putString(name, STATE_NEW).apply()
            AppLog.i(TAG, "flight log complete: $name")
        } else {
            AppLog.w(TAG, "flight log $name kept its .part name; the next start completes it")
        }
    }

    /**
     * Gives each `.part` file that a crash left its `.csv` name. Call one time at start, before
     * the first [open].
     */
    fun recoverParts() {
        try {
            if (useMediaStore()) {
                for (e in listMediaStore()) {
                    if (!FlightLogCsv.isPartName(e.name)) continue
                    val final = FlightLogCsv.finalName(e.name)
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, e.id)
                    if (renameMediaStore(uri, final)) markRecovered(final)
                }
            } else {
                for (f in legacyDir().listFiles().orEmpty()) {
                    if (!FlightLogCsv.isPartName(f.name)) continue
                    val final = FlightLogCsv.finalName(f.name)
                    if (renameLegacy(f, final)) markRecovered(final)
                }
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "flight log recovery failed: ${t.message}")
        }
    }

    private fun markRecovered(name: String) {
        state.edit().putString(name, STATE_NEW).apply()
        AppLog.i(TAG, "flight log completed after a crash: $name")
    }

    private fun closeStream() {
        runCatching { stream?.close() }
        stream = null
        openName = null
        openUri = null
        openFile = null
    }

    private fun renameMediaStore(uri: Uri, finalName: String): Boolean = try {
        val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, finalName) }
        appContext.contentResolver.update(uri, values, null, null) > 0
    } catch (t: Throwable) {
        AppLog.w(TAG, "rename to $finalName failed: ${t.message}")
        false
    }

    private fun renameLegacy(part: File, finalName: String): Boolean =
        part.renameTo(File(part.parentFile, finalName))

    // ---- The folder limit ----

    /**
     * Deletes files until the folder is below [FOLDER_MAX_BYTES]: uploaded files first, then
     * the oldest. Runs before each new file. It also removes the state entries of files that
     * are gone.
     */
    private fun enforceFolderCap() {
        runCatching {
            val states = state.all
            val names: Set<String>
            if (useMediaStore()) {
                val entries = listMediaStore()
                names = entries.map { it.name }.toSet()
                var total = entries.sumOf { it.size }
                val order = entries.filter { states[it.name] == STATE_UPLOADED } +
                    entries.filter { states[it.name] != STATE_UPLOADED }
                for (e in order) {
                    if (total <= FOLDER_MAX_BYTES) break
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, e.id)
                    if (appContext.contentResolver.delete(uri, null, null) > 0) total -= e.size
                }
            } else {
                val files = legacyDir().listFiles().orEmpty().sortedBy { it.lastModified() }
                names = files.map { it.name }.toSet()
                var total = files.sumOf { it.length() }
                val order = files.filter { states[it.name] == STATE_UPLOADED } +
                    files.filter { states[it.name] != STATE_UPLOADED }
                for (f in order) {
                    if (total <= FOLDER_MAX_BYTES) break
                    val len = f.length()
                    if (f.delete()) total -= len
                }
            }
            val gone = states.keys.filter { it !in names }
            if (gone.isNotEmpty()) {
                val edit = state.edit()
                gone.forEach { edit.remove(it) }
                edit.apply()
            }
        }.onFailure { AppLog.w(TAG, "flight log folder limit failed: ${it.message}") }
    }
}

/** One complete flight log file. [uri] on API 29 and later, [file] below that. */
class FlightLogStoredFile(val name: String, val size: Long, val uri: Uri?, val file: File?)
