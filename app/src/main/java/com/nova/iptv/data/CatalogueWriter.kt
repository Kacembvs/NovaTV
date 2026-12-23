package com.nova.iptv.data

import androidx.room.withTransaction
import com.nova.iptv.data.db.ContentEntity
import com.nova.iptv.data.db.NovaDatabase
import com.nova.iptv.domain.ContentKind
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Stores a downloaded catalogue by comparing it with the saved one, so only real changes are written.
 *
 * Every write to "contents" makes the visible screens query the catalogue again. Rewriting tens of
 * thousands of unchanged rows made TVs stutter; an unchanged catalogue now writes nothing at all.
 * Nothing is deleted before [finish], so an interrupted download keeps the saved catalogue.
 */
internal class CatalogueWriter(
    private val db: NovaDatabase,
    private val profileId: Long,
    private val onProgress: (Int) -> Unit = {},
) {
    private class Saved(val id: Long, val kind: ContentKind, val content: Long, val sortIndex: Int, val tvgId: String?)

    private val dao = db.contentDao()
    private val saved = HashMap<Long, Saved>()
    private val duplicates = ArrayList<Long>()
    private val seen = HashSet<Long>()
    private val receivedKinds = HashSet<ContentKind>()
    private val inserts = ArrayList<ContentEntity>()
    private val updates = ArrayList<ContentEntity>()
    private val moves = ArrayList<Pair<Long, Int>>()
    private var insertLimit = LARGE_BATCH
    private var count = 0

    /** Reads the saved catalogue; must be called once before [add]. */
    suspend fun open() {
        var after = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = dao.pageById(profileId, after, READ_PAGE)
            page.forEach { row ->
                val entry = Saved(row.id, row.kind, contentHash(row), row.sortIndex, row.tvgId)
                if (saved.putIfAbsent(identityHash(row), entry) != null) duplicates += row.id
            }
            if (page.size < READ_PAGE) break
            after = page.last().id
        }
        // First sync: show something quickly, then write in large batches.
        if (saved.isEmpty()) insertLimit = FIRST_BATCH
    }

    suspend fun add(item: ContentEntity) {
        val key = identityHash(item)
        if (!seen.add(key)) return
        receivedKinds += item.kind
        count++
        val old = saved.remove(key)
        when {
            old == null -> inserts += item
            contentHash(item) != old.content || (item.tvgId != null && item.tvgId != old.tvgId) ->
                // Keeps the guide id found by name when the provider gives none.
                updates += item.copy(id = old.id, tvgId = item.tvgId ?: old.tvgId)
            item.sortIndex != old.sortIndex -> moves += old.id to item.sortIndex
        }
        if (inserts.size >= insertLimit || updates.size >= LARGE_BATCH) {
            write(emptyList())
            insertLimit = LARGE_BATCH
        }
        if (count % PROGRESS_STEP == 0) {
            currentCoroutineContext().ensureActive()
            onProgress(count)
        }
    }

    /** Applies the remaining changes and removes what the provider no longer offers. Returns the catalogue size. */
    suspend fun finish(): Int {
        currentCoroutineContext().ensureActive()
        // A section that comes back completely empty is a server problem far more often than a real removal.
        val (removed, kept) = saved.values.partition { it.kind in receivedKinds }
        write(removed.map { it.id } + duplicates)
        count += kept.size
        onProgress(count)
        return count
    }

    private suspend fun write(removedIds: List<Long>) {
        if (inserts.isEmpty() && updates.isEmpty() && moves.isEmpty() && removedIds.isEmpty()) return
        db.withTransaction {
            removedIds.chunked(SQL_VARIABLES).forEach { dao.deleteIds(it) }
            if (updates.isNotEmpty()) dao.updateAll(updates)
            moves.forEach { (id, index) -> dao.setSortIndex(id, index) }
            if (inserts.isNotEmpty()) dao.insertAll(inserts)
        }
        inserts.clear()
        updates.clear()
        moves.clear()
    }

    private companion object {
        const val READ_PAGE = 2_000
        const val FIRST_BATCH = 500
        const val LARGE_BATCH = 5_000
        const val PROGRESS_STEP = 1_000
        const val SQL_VARIABLES = 500

        fun identityHash(item: ContentEntity) = hash(item.kind.name, item.streamRef, item.groupTitle, item.name)

        fun contentHash(item: ContentEntity) =
            hash(item.logo, item.year, item.rating, item.description, item.addedAt?.toString())

        /** 64-bit FNV-1a: small enough to keep a whole catalogue in memory on a TV. */
        fun hash(vararg parts: String?): Long {
            var h = -0x340d631b7bdddcdbL
            for (part in parts) {
                if (part == null) {
                    h = (h xor 0x1FFFFL) * 0x100000001b3L
                } else {
                    for (char in part) h = (h xor char.code.toLong()) * 0x100000001b3L
                }
                h = (h xor 0x10000L) * 0x100000001b3L
            }
            return h
        }
    }
}
