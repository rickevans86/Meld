package com.metrolist.music.playback

import android.content.Context
import android.util.AtomicFile
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.constants.*
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistQueue
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import javax.inject.Inject
import javax.inject.Singleton

internal enum class ContinueCategory { YOUTUBE, SPOTIFY, PODCASTS, NEWS, AUDIOBOOKS, RADIO, NAVIDROME, MEDIA_SERVER, LOCAL_FILES }

internal fun continueCategory(item: MediaMetadata, spotify: Boolean = false, podcastPlaylist: Boolean = false, news: Boolean = false): ContinueCategory = when {
    isAudiobookId(item.id) -> ContinueCategory.AUDIOBOOKS
    isRadioId(item.id) -> ContinueCategory.RADIO
    news -> ContinueCategory.NEWS
    item.isEpisode || item.id.startsWith(PODCAST_EPISODE_ID_PREFIX) || podcastPlaylist -> ContinueCategory.PODCASTS
    isSubsonicId(item.id) -> ContinueCategory.NAVIDROME
    isMediaServerId(item.id) -> ContinueCategory.MEDIA_SERVER
    item.id.startsWith("local:") -> ContinueCategory.LOCAL_FILES
    spotify || item.id.startsWith("spotify:") -> ContinueCategory.SPOTIFY
    else -> ContinueCategory.YOUTUBE
}

internal data class ContinueSession(
    val category: ContinueCategory,
    val queue: PersistQueue,
    val at: Long,
    val finished: Boolean = false,
    val youtubePlaylistId: String? = null,
    val continuation: String? = null,
) : Serializable {
    val item get() = queue.items.getOrNull(queue.mediaItemIndex)
    val key get() = "session:${category.name}:${item?.id}@$at"
}

/** One last actually played queue per source, independent of the persistent-player-queue setting. */
@Singleton
class AutoContinueHistory @Inject constructor(@ApplicationContext context: Context) {
    private val directory = File(context.filesDir, "auto_continue")

    // Call from IO. Keeping completed sessions prevents an older unfinished item resurfacing.
    @Synchronized
    internal fun record(session: ContinueSession): Boolean {
        if (session.item == null) return false
        val previous = read(session.category)
        if ((previous?.at ?: -1) > session.at) return false
        directory.mkdirs()
        val file = AtomicFile(File(directory, session.category.name))
        val stream = file.startWrite()
        try {
            val output = ObjectOutputStream(stream)
            output.writeObject(session)
            output.flush()
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        return previous?.item?.id != session.item?.id || previous?.finished != session.finished || previous?.queue?.title != session.queue.title
    }

    @Synchronized
    internal fun sessions(): List<ContinueSession> = ContinueCategory.entries.mapNotNull(::read)

    private fun read(category: ContinueCategory): ContinueSession? = runCatching {
        ObjectInputStream(AtomicFile(File(directory, category.name)).openRead()).use { it.readObject() as? ContinueSession }
    }.getOrNull()

    companion object {
        const val CATEGORY_EXTRA = "wavelength_continue_category"
        const val TITLE_EXTRA = "wavelength_continue_title"
        const val PLAYLIST_EXTRA = "wavelength_continue_playlist"
        const val CONTINUATION_EXTRA = "wavelength_continue_continuation"
    }
}

internal fun ContinueSession.resumeItems(songs: Map<String, Song>): MediaItemsWithStartPosition? {
    if (finished || item == null) return null
    val items = queue.items.map { metadata -> songs[metadata.id]?.toMediaItem() ?: metadata.toMediaItem() }
    return annotate(MediaItemsWithStartPosition(items, queue.mediaItemIndex,
        if (category == ContinueCategory.RADIO) C.TIME_UNSET else queue.position))
}

internal fun ContinueSession.annotate(result: MediaItemsWithStartPosition): MediaItemsWithStartPosition =
    MediaItemsWithStartPosition(result.mediaItems.map { media ->
        media.buildUpon().setMediaMetadata(media.mediaMetadata.buildUpon().setExtras(
            Bundle(media.mediaMetadata.extras ?: Bundle()).apply {
                putString(AutoContinueHistory.CATEGORY_EXTRA, category.name)
                putString(AutoContinueHistory.TITLE_EXTRA, queue.title)
                putString(AutoContinueHistory.PLAYLIST_EXTRA, youtubePlaylistId)
                putString(AutoContinueHistory.CONTINUATION_EXTRA, continuation)
            }).build()).build()
    }, result.startIndex, result.startPositionMs)

internal fun continuedQueue(result: MediaItemsWithStartPosition): com.metrolist.music.playback.queues.Queue {
    val extras = result.mediaItems.getOrNull(result.startIndex)?.mediaMetadata?.extras
    val title = extras?.getString(AutoContinueHistory.TITLE_EXTRA)
    val playlistId = extras?.getString(AutoContinueHistory.PLAYLIST_EXTRA)
    return if (!playlistId.isNullOrBlank()) {
        com.metrolist.music.playback.queues.YouTubePlaylistQueue(playlistId, title,
            initialSongs = result.mediaItems.mapNotNull { it.localConfiguration?.tag as? MediaMetadata }.map { it.toYTItem() },
            initialContinuation = extras.getString(AutoContinueHistory.CONTINUATION_EXTRA), startIndex = result.startIndex)
    } else com.metrolist.music.playback.queues.ListQueue(title, result.mediaItems, result.startIndex, result.startPositionMs)
}
