package com.nova.iptv.data

import com.nova.iptv.core.toUserMessage
import com.nova.iptv.data.db.ContentEntity
import com.nova.iptv.data.db.NovaDatabase
import com.nova.iptv.data.db.ProfileEntity
import com.nova.iptv.data.source.M3uParser
import com.nova.iptv.data.source.XtreamClient
import com.nova.iptv.domain.ContentKind
import com.nova.iptv.domain.ProfileType
import com.nova.iptv.domain.XTREAM_SERIES_PREFIX
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Downloads a profile catalogue and stores what changed (see [CatalogueWriter]). The UI always reads
 * the saved catalogue, and playback never depends on a running sync.
 */
class SyncManager(
    private val db: NovaDatabase,
    private val profiles: ProfileRepository,
    private val http: OkHttpClient,
    private val xtream: XtreamClient,
    private val scope: CoroutineScope,
    /** Called after a successful catalogue sync (used to refresh the EPG). */
    private val onSynced: suspend (profileId: Long, automatic: Boolean) -> Unit = { _, _ -> },
) {
    sealed interface State {
        data class Running(val loaded: Int) : State
        data class Failed(val message: String) : State
    }

    private val _states = MutableStateFlow<Map<Long, State>>(emptyMap())
    val states: StateFlow<Map<Long, State>> = _states.asStateFlow()

    private val jobs = ConcurrentHashMap<Long, Job>()

    /** [automatic] refreshes wait until nothing is playing before each request to the provider. */
    fun sync(profileId: Long, automatic: Boolean = false) {
        jobs.remove(profileId)?.cancel()
        val job = scope.launch {
            val profile = db.profileDao().get(profileId) ?: return@launch
            setState(profileId, State.Running(0))
            try {
                val count = when (profile.type) {
                    ProfileType.M3U -> syncM3u(profile, automatic)
                    ProfileType.XTREAM -> syncXtream(profile, automatic)
                }
                db.profileDao().markSynced(profileId, System.currentTimeMillis(), count)
                setState(profileId, null)
                onSynced(profileId, automatic)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.toUserMessage()
                db.profileDao().markSyncFailed(profileId, message)
                setState(profileId, State.Failed(message))
            }
        }
        jobs[profileId] = job
        job.invokeOnCompletion { jobs.remove(profileId, job) }
    }

    fun cancel(profileId: Long) {
        jobs.remove(profileId)?.cancel()
        setState(profileId, null)
    }

    /** Runs a sync and waits for it (background worker). */
    suspend fun syncAndWait(profileId: Long) {
        // Never restarts a sync the user has just launched.
        if (jobs[profileId]?.isActive != true) sync(profileId, automatic = true)
        jobs[profileId]?.join()
    }

    private fun setState(profileId: Long, state: State?) {
        _states.update { if (state == null) it - profileId else it + (profileId to state) }
    }

    private suspend fun syncM3u(profile: ProfileEntity, automatic: Boolean): Int {
        val url = profile.url.trim().toHttpUrlOrNull() ?: throw IOException("Adresse de playlist invalide.")
        val batch = writer(profile.id)
        val parser = M3uParser()
        if (automatic) RefreshGate.awaitIdle()
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Le serveur a répondu HTTP ${response.code}.")
            val reader = (response.body ?: throw IOException("Playlist vide.")).charStream().buffered()
            var index = 0
            for (entry in parser.parse(reader)) {
                batch.add(
                    ContentEntity(
                        profileId = profile.id,
                        kind = entry.kind,
                        name = entry.name,
                        groupTitle = entry.group,
                        logo = entry.logo,
                        streamRef = entry.url,
                        tvgId = entry.tvgId,
                        sortIndex = index++,
                    )
                )
            }
        }
        val count = batch.finish()
        db.profileDao().setEpgUrl(profile.id, parser.epgUrl)
        return count
    }

    private suspend fun syncXtream(profile: ProfileEntity, automatic: Boolean): Int {
        val credentials = profiles.credentials(profile)
        suspend fun idle() { if (automatic) RefreshGate.awaitIdle() }
        idle()
        xtream.authenticate(credentials)
        val batch = writer(profile.id)
        var index = 0

        idle()
        val liveCategories = xtream.categories(credentials, "get_live_categories")
        xtream.forEachStream(credentials, "get_live_streams") { item ->
            val id = item["stream_id"] ?: return@forEachStream
            batch.add(
                ContentEntity(
                    profileId = profile.id,
                    kind = ContentKind.LIVE,
                    name = item["name"].orEmpty(),
                    groupTitle = liveCategories[item["category_id"]] ?: M3uParser.DEFAULT_GROUP,
                    logo = item["stream_icon"]?.ifBlank { null },
                    streamRef = "live/$id.ts",
                    tvgId = item["epg_channel_id"]?.ifBlank { null },
                    sortIndex = index++,
                )
            )
        }

        index = MOVIE_INDEX
        idle()
        val vodCategories = xtream.categories(credentials, "get_vod_categories")
        xtream.forEachStream(credentials, "get_vod_streams") { item ->
            val id = item["stream_id"] ?: return@forEachStream
            val extension = item["container_extension"]?.ifBlank { null } ?: "mp4"
            batch.add(
                ContentEntity(
                    profileId = profile.id,
                    kind = ContentKind.MOVIE,
                    name = item["name"].orEmpty(),
                    groupTitle = vodCategories[item["category_id"]] ?: M3uParser.DEFAULT_GROUP,
                    logo = item["stream_icon"]?.ifBlank { null },
                    streamRef = "movie/$id.$extension",
                    sortIndex = index++,
                    year = item["year"]?.ifBlank { null },
                    rating = item["rating"]?.ifBlank { null },
                    addedAt = item["added"]?.toLongOrNull()?.times(1000),
                )
            )
        }

        index = SERIES_INDEX
        idle()
        val seriesCategories = xtream.categories(credentials, "get_series_categories")
        xtream.forEachStream(credentials, "get_series") { item ->
            val id = item["series_id"] ?: return@forEachStream
            batch.add(
                ContentEntity(
                    profileId = profile.id,
                    kind = ContentKind.SERIES,
                    name = item["name"].orEmpty(),
                    groupTitle = seriesCategories[item["category_id"]] ?: M3uParser.DEFAULT_GROUP,
                    logo = item["cover"]?.ifBlank { null },
                    streamRef = "$XTREAM_SERIES_PREFIX$id",
                    sortIndex = index++,
                    year = (item["releaseDate"] ?: item["release_date"])?.take(4)?.ifBlank { null },
                    rating = item["rating"]?.ifBlank { null },
                    description = item["plot"]?.ifBlank { null },
                    addedAt = item["last_modified"]?.toLongOrNull()?.times(1000),
                )
            )
        }
        return batch.finish()
    }

    private suspend fun writer(profileId: Long) =
        CatalogueWriter(db, profileId) { setState(profileId, State.Running(it)) }.also { it.open() }

    private companion object {
        /** Each kind has its own numbering, so a new channel does not shift every film and series. */
        const val MOVIE_INDEX = 1_000_000
        const val SERIES_INDEX = 2_000_000
    }
}
