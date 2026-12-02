package tv.plexflix.app.data

import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Where viewers got to in downloads, kept on the device. Playing a download reports to the
 * server as usual (so it shows in Plex and Tautulli); when the server can't be reached the
 * position is kept here instead, used to resume, and sent on to the server once it's back
 * (see [App.syncOfflineProgress]), so Continue Watching and watched marks catch up.
 *
 * Small (one entry per title played); read and written off the main thread.
 */
class OfflineProgress(private val file: File) {

    data class Entry(
        val ratingKey: String,
        val timeMs: Long,
        val durationMs: Long,
        /** When it was played to here (ms since 1970). */
        val at: Long,
        /** Already told to the server. */
        val synced: Boolean,
    ) {
        /** Near enough the end to count as watched, as Plex does. */
        val finished get() = durationMs > 0 && timeMs >= durationMs * 0.9
    }

    private val lock = Any()

    private fun readAll(): MutableMap<String, Entry> = try {
        if (!file.exists()) mutableMapOf() else {
            val o = JSONObject(file.readText())
            o.keys().asSequence().associateWith { k ->
                val e = o.getJSONObject(k)
                Entry(k, e.optLong("time"), e.optLong("duration"), e.optLong("at"), e.optBoolean("synced"))
            }.toMutableMap()
        }
    } catch (e: Exception) {
        Log.w("SamFlix", "Offline progress unreadable; starting afresh", e)
        mutableMapOf()
    }

    private fun writeAll(all: Map<String, Entry>) {
        val o = JSONObject()
        // Synced entries only matter for a while (resume); keep the 200 most recent.
        all.values.sortedByDescending { it.at }.take(200).forEach { e ->
            o.put(e.ratingKey, JSONObject().put("time", e.timeMs).put("duration", e.durationMs).put("at", e.at).put("synced", e.synced))
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }

    /** Where a title got to. [synced]: the server has been told. */
    fun record(ratingKey: String, timeMs: Long, durationMs: Long, synced: Boolean) = synchronized(lock) {
        val all = readAll()
        // A report the server missed stays owed even if a later one gets through only partly.
        all[ratingKey] = Entry(ratingKey, timeMs, durationMs, System.currentTimeMillis(), synced)
        writeAll(all)
    }

    fun get(ratingKey: String): Entry? = synchronized(lock) { readAll()[ratingKey] }

    /** Positions the server hasn't been told about yet. */
    fun pending(): List<Entry> = synchronized(lock) { readAll().values.filter { !it.synced } }

    fun markSynced(ratingKey: String, at: Long) = synchronized(lock) {
        val all = readAll()
        val e = all[ratingKey] ?: return@synchronized
        // Only if nothing newer was recorded meanwhile.
        if (e.at == at) { all[ratingKey] = e.copy(synced = true); writeAll(all) }
    }
}
