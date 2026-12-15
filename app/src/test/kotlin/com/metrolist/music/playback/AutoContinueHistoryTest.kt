package com.metrolist.music.playback

import android.app.Application
import androidx.media3.common.C
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistQueue
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AutoContinueHistoryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    @Before fun clear() { File(context.filesDir, "auto_continue").deleteRecursively() }
    private fun track(id: String, episode: Boolean = false) = MediaMetadata(id, id, emptyList(), 600, isEpisode = episode)
    private fun session(category: ContinueCategory, id: String, at: Long, finished: Boolean = false) =
        ContinueSession(category, PersistQueue("Playlist", listOf(track(id)), 0, 125_000), at, finished)

    @Test fun `many podcasts leave one last session after restart and do not crowd out other categories`() {
        val history = AutoContinueHistory(context)
        repeat(25) { history.record(session(ContinueCategory.PODCASTS, "podcast:$it", it.toLong())) }
        history.record(session(ContinueCategory.RADIO, "radio:station", 26))
        history.record(session(ContinueCategory.YOUTUBE, "music", 27))
        val saved = AutoContinueHistory(context).sessions()
        assertEquals(3, saved.size)
        assertEquals("podcast:24", saved.single { it.category == ContinueCategory.PODCASTS }.item!!.id)
        assertEquals("radio:station", saved.single { it.category == ContinueCategory.RADIO }.item!!.id)
    }

    @Test fun `completion is retained instead of resurrecting an older unfinished item`() {
        val history = AutoContinueHistory(context)
        history.record(session(ContinueCategory.AUDIOBOOKS, "audiobook:first", 1))
        history.record(session(ContinueCategory.AUDIOBOOKS, "audiobook:last", 3, finished = true))
        history.record(session(ContinueCategory.AUDIOBOOKS, "audiobook:first", 2)) // delayed IO write
        val saved = AutoContinueHistory(context).sessions().single()
        assertEquals("audiobook:last", saved.item!!.id)
        assertTrue(saved.finished)
        assertNull(saved.resumeItems(emptyMap()))
    }

    @Test fun `playlist queue position title and source survive restart and resume`() {
        val original = ContinueSession(ContinueCategory.SPOTIFY,
            PersistQueue("Road trip", listOf(track("one"), track("two"), track("three")), 1, 97_123), 10)
        AutoContinueHistory(context).record(original)
        val restored = AutoContinueHistory(context).sessions().single()
        val playable = restored.resumeItems(emptyMap())!!
        assertEquals(listOf("one", "two", "three"), playable.mediaItems.map { it.mediaId })
        assertEquals(1, playable.startIndex)
        assertEquals(97_123, playable.startPositionMs)
        assertEquals("SPOTIFY", playable.mediaItems[1].mediaMetadata.extras!!.getString(AutoContinueHistory.CATEGORY_EXTRA))
        assertEquals("Road trip", playable.mediaItems[1].mediaMetadata.extras!!.getString(AutoContinueHistory.TITLE_EXTRA))
    }

    @Test fun `radio resumes live instead of seeking into the previous stream`() {
        val result = session(ContinueCategory.RADIO, "radio:station", 1).resumeItems(emptyMap())!!
        assertEquals(C.TIME_UNSET, result.startPositionMs)
    }

    @Test fun `source classification separates music podcasts news and books including YouTube podcasts`() {
        assertEquals(ContinueCategory.YOUTUBE, continueCategory(track("yt")))
        assertEquals(ContinueCategory.SPOTIFY, continueCategory(track("yt"), spotify = true))
        assertEquals(ContinueCategory.PODCASTS, continueCategory(track("yt"), spotify = true, podcastPlaylist = true))
        assertEquals(ContinueCategory.PODCASTS, continueCategory(track("podcast:episode")))
        assertEquals(ContinueCategory.PODCASTS, continueCategory(track("yt", episode = true)))
        assertEquals(ContinueCategory.NEWS, continueCategory(track("podcast:news"), news = true))
        assertEquals(ContinueCategory.AUDIOBOOKS, continueCategory(track("audiobook:abs:book:0")))
        assertEquals(ContinueCategory.NAVIDROME, continueCategory(track("subsonic:track")))
        assertEquals(ContinueCategory.MEDIA_SERVER, continueCategory(track("mediaserver:track")))
        assertEquals(ContinueCategory.LOCAL_FILES, continueCategory(track("local:track")))
        assertEquals(ContinueCategory.RADIO, continueCategory(track("radio:station")))
    }

    @Test fun `a corrupt category does not hide other listening sessions`() {
        val history = AutoContinueHistory(context)
        history.record(session(ContinueCategory.RADIO, "radio:station", 1))
        File(context.filesDir, "auto_continue/PODCASTS").writeText("interrupted file")
        assertEquals(listOf(ContinueCategory.RADIO), history.sessions().map { it.category })
    }
    @Test fun `YouTube playlist keeps remaining page continuation when resumed`() = kotlinx.coroutines.runBlocking {
        val saved = session(ContinueCategory.YOUTUBE, "video", 1).copy(youtubePlaylistId = "PL-test", continuation = "next-page")
        val playback = saved.resumeItems(emptyMap())!!
        val queue = continuedQueue(playback)
        assertTrue(queue is com.metrolist.music.playback.queues.YouTubePlaylistQueue)
        assertTrue(queue.hasNextPage())
        assertEquals("PL-test", (queue as com.metrolist.music.playback.queues.YouTubePlaylistQueue).playlistId)
        assertEquals("Playlist", queue.getInitialStatus().title)
        assertEquals(listOf("video"), queue.getInitialStatus().items.map { it.mediaId })
        val finishedPages = continuedQueue(saved.copy(continuation = null).resumeItems(emptyMap())!!)
        assertFalse(finishedPages.hasNextPage())
    }
    @Test fun `position-only saves do not refresh the entire car list but completion does`() {
        val history = AutoContinueHistory(context)
        val first = session(ContinueCategory.PODCASTS, "podcast:episode", 1)
        assertTrue(history.record(first))
        assertFalse(history.record(first.copy(at = 2, queue = first.queue.copy(position = 200_000))))
        assertTrue(history.record(first.copy(at = 3, finished = true)))
    }
}
