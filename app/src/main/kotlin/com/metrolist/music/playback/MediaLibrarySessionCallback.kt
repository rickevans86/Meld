/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.metrolist.music.podcasts.PodcastFavourites
import androidx.annotation.DrawableRes
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.models.filterVideoSongs
import com.metrolist.innertube.utils.completed
import com.metrolist.music.R
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyMapper
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.MediaSessionConstants
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.extensions.toggleRepeatMode
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.utils.SpotifyTokenManager
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.ArtistNameAliases
import com.metrolist.music.utils.get
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.joinToArtistString
import com.metrolist.music.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import javax.inject.Inject
import com.metrolist.music.constants.AndroidAutoSearchLocalLimitKey
import com.metrolist.music.constants.AndroidAutoSectionsOrderKey
import com.metrolist.music.constants.hiddenAutoSections
import com.metrolist.music.constants.AndroidAutoYouTubePlaylistsKey
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.ui.screens.settings.AndroidAutoSection
import com.metrolist.music.ui.screens.settings.deserializeSections
import com.metrolist.music.ui.screens.settings.serializeSections
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope

class MediaLibrarySessionCallback
@Inject
constructor(
    @ApplicationContext val context: Context,
    val database: MusicDatabase,
    val downloadUtil: DownloadUtil,
    private val autoExtras: AutoLibraryExtras,
) : MediaLibrarySession.Callback {
    private val scope = CoroutineScope(Dispatchers.Main) + Job()
    lateinit var service: MusicService
    var toggleLike: () -> Unit = {}
    var toggleStartRadio: () -> Unit = {}
    var toggleLibrary: () -> Unit = {}
    var addToTargetPlaylist: () -> Unit = {}

    private val spotifyMapper by lazy { SpotifyYouTubeMapper(database) }

    fun release() {
        scope.cancel()
    }

    companion object {
        private const val TAG = "MediaLibraryCallback"
        private const val SPOTIFY_RESOLVE_TIMEOUT_MS = 30_000L
        private const val SPOTIFY_MAX_PLAYLIST_TRACKS = 100
        private const val YT_PLAYLISTS_TIMEOUT_MS = 8_000L
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val connectionResult = super.onConnect(session, controller)
        return MediaSession.ConnectionResult.accept(
            connectionResult.availableSessionCommands
                .buildUpon()
                .add(AutoPodcastFavourites.AddCommand)
                .add(AutoPodcastFavourites.RemoveCommand)
                .add(MediaSessionConstants.CommandToggleLike)
                .add(MediaSessionConstants.CommandToggleStartRadio)
                .add(MediaSessionConstants.CommandToggleLibrary)
                .add(MediaSessionConstants.CommandToggleShuffle)
                .add(MediaSessionConstants.CommandToggleRepeatMode)
                .add(MediaSessionConstants.CommandAddToTargetPlaylist)
                .add(MediaSessionConstants.CommandRadioPreviousStation)
                .add(MediaSessionConstants.CommandSkipBack)
                .add(MediaSessionConstants.CommandSkipForward)
                .add(MediaSessionConstants.CommandSeekBack)
                .add(MediaSessionConstants.CommandSeekForward)
                .build(),
            connectionResult.availablePlayerCommands,
        )
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        if (customCommand.customAction == AutoPodcastFavourites.ADD || customCommand.customAction == AutoPodcastFavourites.REMOVE) {
            return scope.future(Dispatchers.IO) {
                val mediaId = args.getString(androidx.media3.session.MediaConstants.EXTRA_KEY_MEDIA_ID)
                if (mediaId == null || autoExtras.podcastChannelItem(mediaId) == null) {
                    return@future SessionResult(SessionError.ERROR_BAD_VALUE)
                }
                PodcastFavourites.setFavourite(context.dataStore, mediaId, customCommand.customAction == AutoPodcastFavourites.ADD)
                SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply {
                    putString(AutoPodcastFavourites.REFRESH_ITEM, mediaId)
                })
            }
        }
        when (customCommand.customAction) {
            MediaSessionConstants.ACTION_TOGGLE_LIKE -> toggleLike()
            MediaSessionConstants.ACTION_TOGGLE_START_RADIO -> toggleStartRadio()
            MediaSessionConstants.ACTION_TOGGLE_LIBRARY -> toggleLibrary()
            MediaSessionConstants.ACTION_TOGGLE_SHUFFLE -> session.player.shuffleModeEnabled =
                !session.player.shuffleModeEnabled

            MediaSessionConstants.ACTION_TOGGLE_REPEAT_MODE -> session.player.toggleRepeatMode()
            MediaSessionConstants.ACTION_RADIO_PREVIOUS_STATION -> {
                val result = if (RadioMediaButtons.previousStation(service.player)) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE
                return Futures.immediateFuture(SessionResult(result))
            }
            MediaSessionConstants.ACTION_ADD_TO_TARGET_PLAYLIST -> addToTargetPlaylist()
            MediaSessionConstants.ACTION_SKIP_BACK -> service.podcastSkip(forward = false)
            MediaSessionConstants.ACTION_SKIP_FORWARD -> service.podcastSkip(forward = true)
            MediaSessionConstants.ACTION_SEEK_BACK -> service.podcastSeekButton(forward = false)
            MediaSessionConstants.ACTION_SEEK_FORWARD -> service.podcastSeekButton(forward = true)
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo
    ): ListenableFuture<MediaItemsWithStartPosition> =
        Futures.immediateFuture(
            MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET),
        )

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(
            LibraryResult.ofItem(
                MediaItem
                    .Builder()
                    .setMediaId(MusicService.ROOT)
                    .setMediaMetadata(
                        MediaMetadata
                            .Builder()
                            .setIsPlayable(false)
                            .setIsBrowsable(true)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                            .build(),
                    ).build(),
                MediaLibraryService.LibraryParams.Builder()
                    .setExtras(
                        Bundle().apply {
                            params?.extras?.let { putAll(it) }
                            // Tells Android Auto to show its search button
                            putBoolean("android.media.browse.SEARCH_SUPPORTED", context.dataStore.get(com.metrolist.music.constants.OfflineModeKey, false).not())
                        },
                    ).build(),
            ),
        )

    private val browseParents = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun offlineRefreshParents(): List<String> = browseParents.toList()

    override fun onSubscribe(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> =
        Futures.immediateFuture(
            if (isBrowsableMediaId(parentId) || autoExtras.isBrowsable(parentId)) {
                browseParents.add(parentId)
                LibraryResult.ofVoid(params)
            } else {
                LibraryResult.ofError(SessionError.ERROR_BAD_VALUE, params)
            },
        )

    /** Saved artists, then artists from downloaded and local songs. */
    private suspend fun autoArtists(): List<MediaItem> {
        val saved = database.artistsByCreateDateAsc().first()
        return saved.map { artist ->
            browsableMediaItem(
                "${MusicService.ARTIST}/${artist.id}",
                ArtistNameAliases.resolve(artist.id, artist.artist.name),
                context.resources.getQuantityString(R.plurals.n_song, artist.songCount, artist.songCount),
                artist.artist.thumbnailUrl?.toUri(),
                MediaMetadata.MEDIA_TYPE_ARTIST,
            )
        } + autoExtras.poolArtists(saved.mapTo(HashSet()) { it.id })
    }

    /** Saved albums, then albums from downloaded and local songs. */
    private suspend fun autoAlbums(): List<MediaItem> {
        val saved = database.albumsByCreateDateAsc().first()
        return saved.map { album ->
            browsableMediaItem(
                "${MusicService.ALBUM}/${album.id}",
                album.album.title,
                album.artists.joinToString { ArtistNameAliases.resolve(it.id, it.name) },
                album.album.thumbnailUrl?.toUri(),
                MediaMetadata.MEDIA_TYPE_ALBUM,
            )
        } + autoExtras.poolAlbums(saved.mapTo(HashSet()) { it.album.title.lowercase() })
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        scope.future(Dispatchers.IO) {
            try {
                if (context.dataStore.data.first()[com.metrolist.music.constants.OfflineModeKey] == true) {
                    if (parentId == MusicService.ROOT) {
                        val items = listOf(AutoLibraryExtras.PODCASTS, AutoLibraryExtras.AUDIOBOOKS, AutoLibraryExtras.LOCAL_FILES)
                            .map(autoExtras::rootItem)
                        return@future LibraryResult.ofItemList(items.paginate(page, pageSize), params)
                    }
                    if (!autoOfflineBrowseAllowed(parentId)) {
                        return@future LibraryResult.ofItemList(emptyList<MediaItem>(), params)
                    }
                }
                autoExtras.children(parentId)?.let { children ->
                    return@future LibraryResult.ofItemList(children.paginate(page, pageSize), params)
                }

                loadLocalChildren(parentId, page, pageSize)?.let { children ->
                    return@future LibraryResult.ofItemList(children, params)
                }

                val children = when (parentId) {
                    MusicService.ROOT -> {
                        val sectionsRaw = context.dataStore.get(
                            AndroidAutoSectionsOrderKey,
                            serializeSections(AndroidAutoSection.values().map { it to true })
                        )
                        val sections = deserializeSections(sectionsRaw)
                        // Ensure the Spotify token is loaded from DataStore before checking auth.
                        // Android Auto can request ROOT children before App's async init finishes,
                        // which would otherwise hide Spotify sections until reconnect.
                        val spotifyLoggedIn = SpotifyTokenManager.ensureAuthenticated()
                        // Features switched off in Settings → Features don't show in Android Auto
                        val hiddenByFeatures = context.dataStore.data.first().hiddenAutoSections()
                        sections
                            .filter { (section, enabled) ->
                                enabled && section.id !in hiddenByFeatures && when (section) {
                                    AndroidAutoSection.SPOTIFY -> spotifyLoggedIn
                                    else -> true
                                }
                            }
                            .ifEmpty { listOf(AndroidAutoSection.YOUTUBE to true) }
                            .map { (section, _) ->
                                when (section) {
                                    // One YouTube page: liked songs pinned first, then playlists
                                    AndroidAutoSection.YOUTUBE -> browsableMediaItem(
                                        MusicService.PLAYLIST,
                                        context.getString(R.string.auto_youtube),
                                        null,
                                        drawableUri(R.drawable.library_music_outlined),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                                    )
                                   AndroidAutoSection.SONGS -> browsableMediaItem(
                                        MusicService.SONG,
                                        context.getString(R.string.songs),
                                        null,
                                        drawableUri(R.drawable.music_note),
                                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                    )
                                    AndroidAutoSection.ARTISTS -> browsableMediaItem(
                                        MusicService.ARTIST,
                                        context.getString(R.string.artists),
                                        null,
                                        drawableUri(R.drawable.artist),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS,
                                    )
                                    AndroidAutoSection.ALBUMS -> browsableMediaItem(
                                        MusicService.ALBUM,
                                        context.getString(R.string.albums),
                                        null,
                                        drawableUri(R.drawable.album),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                                    )
                                    // One Spotify page: liked songs pinned first, then Spotify playlists
                                    AndroidAutoSection.SPOTIFY -> browsableMediaItem(
                                        MusicService.SPOTIFY_PLAYLIST,
                                        context.getString(R.string.auto_spotify),
                                        null,
                                        drawableUri(R.drawable.spotify),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                                    )
                                    AndroidAutoSection.LOCAL_FILES -> autoExtras.rootItem(AutoLibraryExtras.LOCAL_FILES)
                                    AndroidAutoSection.AUDIOBOOKS -> autoExtras.rootItem(AutoLibraryExtras.AUDIOBOOKS)
                                    AndroidAutoSection.PODCASTS -> autoExtras.rootItem(AutoLibraryExtras.PODCASTS)
                                    AndroidAutoSection.NEWS -> autoExtras.rootItem(AutoLibraryExtras.NEWS)
                                    AndroidAutoSection.RADIO -> autoExtras.rootItem(AutoLibraryExtras.RADIO)
                                    AndroidAutoSection.CONTINUE -> autoExtras.rootItem(AutoLibraryExtras.CONTINUE)
                                    AndroidAutoSection.SUBSONIC -> autoExtras.rootItem(AutoLibraryExtras.SUBSONIC)
                                    AndroidAutoSection.MEDIA_SERVER -> autoExtras.rootItem(AutoLibraryExtras.MEDIA_SERVER)
                                }
                            }
                    }


                    MusicService.SONG -> autoExtras.visibleLibrarySongs(database.songsByCreateDateAsc().first())
                        .map { it.toMediaItem(parentId) }

                    MusicService.ARTIST -> autoArtists()

                    MusicService.ALBUM -> autoAlbums()

                    MusicService.PLAYLIST -> {
                        val likedSongCount = database.likedSongsCount().first()
                        val downloadedSongCount = downloadedYouTubeSongs().size
                        val showYoutubePlaylists = context.dataStore.get(AndroidAutoYouTubePlaylistsKey, false)

                        // Playlists pinned in the Library come right after Liked songs
                        val pins = libraryPins()
                        val allPlaylists = database.playlistsByCreateDateAsc().first()
                        val pinnedPlaylists = pins.mapNotNull { key ->
                            key.removePrefix("playlist:").takeIf { key.startsWith("playlist:") }
                                ?.let { id -> allPlaylists.firstOrNull { it.id == id } }
                        }
                        // Build local playlists immediately
                        val localItems = listOf(
                            browsableMediaItem(
                                "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                                context.getString(R.string.liked_songs),
                                // Android Auto can't show a logo beside the name, so the source leads the second line
                                "YouTube · " + context.resources.getQuantityString(R.plurals.n_song, likedSongCount, likedSongCount),
                                drawableUri(R.drawable.favorite),
                                MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            ),
                        ) + pinnedPlaylists.map { playlist ->
                            browsableMediaItem(
                                "${MusicService.PLAYLIST}/${playlist.id}",
                                playlist.playlist.name,
                                (if (playlist.playlist.browseId != null) "YouTube · " else "") +
                                    context.resources.getQuantityString(R.plurals.n_song, playlist.songCount, playlist.songCount),
                                playlist.thumbnails.firstOrNull()?.toUri(),
                                MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            )
                        } + listOf(
                            browsableMediaItem(
                                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
                                context.getString(R.string.downloaded_songs),
                                context.resources.getQuantityString(R.plurals.n_song, downloadedSongCount, downloadedSongCount),
                                drawableUri(R.drawable.download),
                                MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            ),
                        ) + allPlaylists.filterNot { it in pinnedPlaylists }.map { playlist ->
                            browsableMediaItem(
                                "${MusicService.PLAYLIST}/${playlist.id}",
                                playlist.playlist.name,
                                (if (playlist.playlist.browseId != null) "YouTube · " else "") +
                                    context.resources.getQuantityString(R.plurals.n_song, playlist.songCount, playlist.songCount),
                                playlist.thumbnails.firstOrNull()?.toUri(),
                                MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            )
                        }

                        val youtubeItems = if (showYoutubePlaylists) fetchYouTubePlaylistItems() else emptyList()
                        // Spotify playlists have their own Spotify page now
                        localItems + youtubeItems
                    }

                    MusicService.SPOTIFY_PLAYLIST -> {
                        // Liked songs pinned to the top of the Spotify page
                        val liked = browsableMediaItem(
                            "${MusicService.SPOTIFY_PLAYLIST}/liked_songs",
                            context.getString(R.string.spotify_liked_songs),
                            "Spotify",
                            drawableUri(R.drawable.favorite),
                            MediaMetadata.MEDIA_TYPE_PLAYLIST,
                        )
                        if (SpotifyTokenManager.ensureAuthenticated()) {
                            // Spotify playlists pinned in the Library come right after Liked songs
                            val pinnedIds = libraryPins().filter { it.startsWith("spotify:") }
                                .map { "${MusicService.SPOTIFY_PLAYLIST}/${it.removePrefix("spotify:")}" }
                            val playlists = fetchSpotifyPlaylistItems()
                            val pinned = pinnedIds.mapNotNull { id -> playlists.firstOrNull { it.mediaId == id } }
                            listOf(liked) + pinned + playlists.filterNot { it in pinned }
                        } else {
                            emptyList()
                        }
                    }

                    else ->
                        when {
                            parentId.startsWith("${MusicService.ARTIST}/") ->
                                database.artistSongsByCreateDateAsc(parentId.removePrefix("${MusicService.ARTIST}/"))
                                    .first().map {
                                    it.toMediaItem(parentId)
                                }

                            parentId.startsWith("${MusicService.ALBUM}/") ->
                                database.albumSongs(parentId.removePrefix("${MusicService.ALBUM}/"))
                                    .first().map {
                                    it.toMediaItem(parentId)
                                }

                            parentId.startsWith("${MusicService.PLAYLIST}/") -> {
                                val playlistId = parentId.removePrefix("${MusicService.PLAYLIST}/")
                                val songs = when (playlistId) {
                                    PlaylistEntity.LIKED_PLAYLIST_ID -> database.likedSongs(
                                        SongSortType.CREATE_DATE,
                                        true
                                    )

                                    PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> {
                                        kotlinx.coroutines.flow.flowOf(downloadedYouTubeSongs())
                                    }

                                    else ->
                                        database.playlistSongs(playlistId).map { list ->
                                            list.map { it.song }
                                        }
                                }.first()

                                // Add shuffle item at the top
                                listOf(
                                    MediaItem.Builder()
                                        .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle(context.getString(R.string.shuffle))
                                                .setArtworkUri(drawableUri(R.drawable.shuffle))
                                                .setIsPlayable(true)
                                                .setIsBrowsable(false)
                                                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                                .build()
                                        ).build()
                                ) + songs.map { it.toMediaItem(parentId) }
                            }

                            parentId.startsWith("${MusicService.SPOTIFY_PLAYLIST}/") -> {
                                val playlistId = parentId.removePrefix("${MusicService.SPOTIFY_PLAYLIST}/")
                                fetchSpotifyPlaylistTracks(parentId, playlistId)
                            }

                            parentId.startsWith("${MusicService.YOUTUBE_PLAYLIST}/") -> {
                                val playlistId = parentId.removePrefix("${MusicService.YOUTUBE_PLAYLIST}/")
                                try {
                                    val songs = YouTube.playlist(playlistId).getOrNull()?.songs
                                        ?.take(100)
                                        ?.filterExplicit(context.dataStore.get(HideExplicitKey, false))
                                        ?.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                                        ?: emptyList()

                                    // Add shuffle item at the top
                                    listOf(
                                        MediaItem.Builder()
                                            .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle(context.getString(R.string.shuffle))
                                                    .setArtworkUri(drawableUri(R.drawable.shuffle))
                                                    .setIsPlayable(true)
                                                    .setIsBrowsable(false)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                                    .build()
                                            ).build()
                                    ) + songs.map { songItem ->
                                        MediaItem.Builder()
                                            .setMediaId("$parentId/${songItem.id}")
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle(songItem.title)
                                                    .setSubtitle(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                                        ArtistNameAliases.resolve(it.id, it.name)
                                                    })
                                                    .setArtist(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                                        ArtistNameAliases.resolve(it.id, it.name)
                                                    })
                                                    .setArtworkUri(songItem.thumbnail.toUri())
                                                    .setIsPlayable(true)
                                                    .setIsBrowsable(false)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                                    .build()
                                            )
                                            .build()
                                    }
                                } catch (e: Exception) {
                                    reportException(e)
                                    emptyList()
                                }
                            }

                            else -> emptyList()
                        }
                }
                LibraryResult.ofItemList(children.paginate(page, pageSize), params)
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofItemList(emptyList(), params)
            }
        }

    private suspend fun loadLocalChildren(
        parentId: String,
        page: Int,
        pageSize: Int,
    ): List<MediaItem>? {
        val request = androidAutoPageRequest(page, pageSize)
        return when {
            // Saved artists/albums plus ones from downloaded and local songs (Wavelength)
            parentId == MusicService.ARTIST -> autoArtists().drop(request.offset).take(request.limit)

            parentId == MusicService.ALBUM -> autoAlbums().drop(request.offset).take(request.limit)

            parentId == MusicService.PLAYLIST ->
                loadPlaylistContainers(request)

            // Local files follow the Music folders settings; copies collapse (Wavelength)
            parentId == MusicService.SONG ->
                autoExtras.visibleLibrarySongs(database.songsByCreateDateAsc().first())
                    .drop(request.offset).take(request.limit)
                    .map { it.toMediaItem(parentId) }

            parentId.startsWith("${MusicService.ARTIST}/") ->
                database.artistSongsByCreateDateAsc(
                    parentId.removePrefix("${MusicService.ARTIST}/"),
                    request.limit,
                    request.offset,
                ).map { it.toMediaItem(parentId) }

            parentId.startsWith("${MusicService.ALBUM}/") ->
                database.albumSongs(
                    parentId.removePrefix("${MusicService.ALBUM}/"),
                    request.limit,
                    request.offset,
                ).map { it.toMediaItem(parentId) }

            parentId.startsWith("${MusicService.PLAYLIST}/") ->
                loadPlaylistChildren(parentId, request)

            else -> null
        }
    }

    private suspend fun downloadedYouTubeSongs(): List<Song> {
        val downloads = downloadUtil.downloads.value
        val songs = downloads.values.filter { it.state == Download.STATE_COMPLETED }
            .map { it.request.id }.chunked(500).flatMap { database.getSongsByIds(it) }
        return autoDownloadedYouTubeSongs(songs, downloads)
    }

    private suspend fun loadPlaylistContainers(request: AndroidAutoPageRequest): List<MediaItem> {
        val builtInItems =
            if (request.offset < 2 && request.limit > 0) {
                val likedSongCount = database.likedSongsCount().first()
                val downloadedSongCount = downloadedYouTubeSongs().size
                listOf(
                    browsableMediaItem(
                        "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                        context.getString(R.string.liked_songs),
                        context.resources.getQuantityString(R.plurals.n_song, likedSongCount, likedSongCount),
                        drawableUri(R.drawable.favorite),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    ),
                    browsableMediaItem(
                        "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
                        context.getString(R.string.downloaded_songs),
                        context.resources.getQuantityString(
                            R.plurals.n_song,
                            downloadedSongCount,
                            downloadedSongCount,
                        ),
                        drawableUri(R.drawable.download),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    ),
                ).drop(request.offset).take(request.limit)
            } else {
                emptyList()
            }
        val playlistRequest = request.afterLeadingItems(2)
        val playlists =
            if (playlistRequest.limit == 0) {
                emptyList()
            } else {
                database.playlistsByCreateDateAsc(playlistRequest.limit, playlistRequest.offset)
            }
        return builtInItems + playlists.map { playlist ->
            browsableMediaItem(
                "${MusicService.PLAYLIST}/${playlist.id}",
                playlist.playlist.name,
                context.resources.getQuantityString(R.plurals.n_song, playlist.songCount, playlist.songCount),
                playlist.thumbnails.firstOrNull()?.toUri(),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            )
        }
    }

    private suspend fun loadPlaylistChildren(
        parentId: String,
        request: AndroidAutoPageRequest,
    ): List<MediaItem> {
        val playlistId = parentId.removePrefix("${MusicService.PLAYLIST}/")
        val includeShuffle = request.offset == 0 && request.limit > 0
        val songRequest = request.afterLeadingItems(1)
        val songs = when {
            songRequest.limit == 0 -> emptyList()
            playlistId == PlaylistEntity.LIKED_PLAYLIST_ID ->
                database.likedSongsByCreateDateDesc(songRequest.limit, songRequest.offset)

            playlistId == PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> {
                downloadedYouTubeSongs().drop(songRequest.offset).take(songRequest.limit)
            }

            else ->
                database.playlistSongs(playlistId, songRequest.limit, songRequest.offset)
                    .map { it.song }
        }

        return buildList {
            if (includeShuffle) {
                add(
                    MediaItem.Builder()
                        .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(context.getString(R.string.shuffle))
                                .setArtworkUri(drawableUri(R.drawable.shuffle))
                                .setIsPlayable(true)
                                .setIsBrowsable(false)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                .build()
                        ).build()
                )
            }
            addAll(songs.map { it.toMediaItem(parentId) })
        }
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        scope.future(Dispatchers.IO) {
            try {
                autoExtras.podcastChannelItem(mediaId)?.let { return@future LibraryResult.ofItem(it, null) }
                database.song(mediaId).first()?.toMediaItem()?.let {
                    LibraryResult.ofItem(it, null)
                } ?: LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        session.notifySearchResultChanged(browser, query, 1, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return scope.future(Dispatchers.IO) {
            if (context.dataStore.get(com.metrolist.music.constants.OfflineModeKey, false) || query.isEmpty()) {
                return@future LibraryResult.ofItemList(emptyList(), params)
            }

            try {
                val searchResults = mutableListOf<MediaItem>()
                val limit = context.dataStore.get(AndroidAutoSearchLocalLimitKey, 75)

                val allLocalSongs = database.searchSongsExtended(query, limit).first()
                allLocalSongs.forEach { song ->
                    searchResults.add(song.toMediaItem(
                        path = "${MusicService.SEARCH}/$query",
                        isPlayable = true,
                        isBrowsable = false,
                    ))
                }

                try {
                    val onlineResults = YouTube.search(query, YouTube.SearchFilter.FILTER_SONG)
                        .getOrNull()
                        ?.items
                        ?.filterIsInstance<SongItem>()
                        ?.filterExplicit(context.dataStore.get(HideExplicitKey, false))
                        ?.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                        ?.filter { onlineSong ->
                            !allLocalSongs.any { localSong ->
                                localSong.id == onlineSong.id ||
                                (localSong.song.title.equals(onlineSong.title, ignoreCase = true) &&
                                 localSong.artists.any { artist ->
                                     onlineSong.artists.any {
                                         it.name.equals(artist.name, ignoreCase = true)
                                     }
                                 })
                            }
                        } ?: emptyList()

                    onlineResults.forEach { songItem ->
                        try {
                            database.query { insert(songItem.toMediaMetadata()) }
                        } catch (e: Exception) {
                        }
                        
                        searchResults.add(
                            MediaItem.Builder()
                                .setMediaId("${MusicService.SEARCH}/$query/${songItem.id}")
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle(songItem.title)
                                        .setSubtitle(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                            ArtistNameAliases.resolve(it.id, it.name)
                                        })
                                        .setArtist(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                            ArtistNameAliases.resolve(it.id, it.name)
                                        })
                                        .setArtworkUri(songItem.thumbnail.toUri())
                                        .setIsPlayable(true)
                                        .setIsBrowsable(false)
                                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                        .build()
                                )
                                .build()
                        )
                    }
                } catch (e: Exception) {
                    reportException(e)
                }
                
                LibraryResult.ofItemList(searchResults, params)
                
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofItemList(emptyList(), params)
            }
        }
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> =
        scope.future(Dispatchers.IO) {
            val defaultResult = MediaItemsWithStartPosition(emptyList(), startIndex, startPositionMs)
            val voiceQuery = mediaItems.firstOrNull()?.requestMetadata?.searchQuery

            val path = if (!voiceQuery.isNullOrBlank()) {
                listOf(MusicService.SEARCH, voiceQuery, "")
            } else {
                mediaItems.firstOrNull()?.mediaId?.split("/")
            } ?: return@future defaultResult

            // Voice: radio stations, podcasts, the news, audiobooks and Navidrome before YouTube
            val spoken = if (!voiceQuery.isNullOrBlank()) autoExtras.voicePlay(voiceQuery) else null
            (spoken ?: autoExtras.playback(path))?.let { result ->
                withContext(Dispatchers.Main) {
                    val title = result.mediaItems.getOrNull(result.startIndex)?.mediaMetadata?.extras
                        ?.getString(AutoContinueHistory.TITLE_EXTRA)
                    // These resolved lists must not inherit pagination/context from the previous source.
                    service.adoptQueue(continuedQueue(result), title, result.mediaItems.size)
                }
                return@future result
            }

            when (path.firstOrNull()) {
                MusicService.SONG -> {
                    val songId = path.getOrNull(1) ?: return@future defaultResult
                    val allSongs = autoExtras.visibleLibrarySongs(database.songsByCreateDateAsc().first())
                    MediaItemsWithStartPosition(
                        allSongs.map { it.toMediaItem() },
                        allSongs.indexOfFirst { it.id == songId }.takeIf { it != -1 } ?: 0,
                        startPositionMs
                    )
                }

                MusicService.ARTIST -> {
                    val songId = path.getOrNull(2) ?: return@future defaultResult
                    val artistId = path.getOrNull(1) ?: return@future defaultResult
                    val songs = database.artistSongsByCreateDateAsc(artistId).first()
                    MediaItemsWithStartPosition(
                        songs.map { it.toMediaItem() },
                        songs.indexOfFirst { it.id == songId }.takeIf { it != -1 } ?: 0,
                        startPositionMs
                    )
                }

                MusicService.ALBUM -> {
                    val songId = path.getOrNull(2) ?: return@future defaultResult
                    val albumId = path.getOrNull(1) ?: return@future defaultResult
                    val albumWithSongs = database.albumWithSongs(albumId).first() ?: return@future defaultResult
                    MediaItemsWithStartPosition(
                        albumWithSongs.songs.map { it.toMediaItem() },
                        albumWithSongs.songs.indexOfFirst { it.id == songId }.takeIf { it != -1 } ?: 0,
                        startPositionMs
                    )
                }

                MusicService.PLAYLIST -> {
                    val songId = path.getOrNull(2) ?: return@future defaultResult
                    val playlistId = path.getOrNull(1) ?: return@future defaultResult
                    val songs = when (playlistId) {
                        PlaylistEntity.LIKED_PLAYLIST_ID -> database.likedSongs(SongSortType.CREATE_DATE, descending = true)
                        PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> {
                            kotlinx.coroutines.flow.flowOf(downloadedYouTubeSongs())
                        }
                        else -> database.playlistSongs(playlistId).map { list ->
                            list.map { it.song }
                        }
                    }.first()

                    // Check if this is a shuffle action
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        MediaItemsWithStartPosition(
                            songs.shuffled().map { it.toMediaItem() },
                            0,
                            C.TIME_UNSET
                        )
                    } else {
                        MediaItemsWithStartPosition(
                            songs.map { it.toMediaItem() },
                            songs.indexOfFirst { it.id == songId }.takeIf { it != -1 } ?: 0,
                            startPositionMs
                        )
                    }
                }

                MusicService.YOUTUBE_PLAYLIST -> {
                    val songId = path.getOrNull(2) ?: return@future defaultResult
                    val playlistId = path.getOrNull(1) ?: return@future defaultResult

                    val songs = try {
                        YouTube.playlist(playlistId).getOrNull()?.songs?.map {
                            it.toMediaItem()
                        } ?: emptyList()
                    } catch (e: Exception) {
                        reportException(e)
                        return@future defaultResult
                    }

                    // Check if this is a shuffle action
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        MediaItemsWithStartPosition(
                            songs.shuffled(),
                            0,
                            C.TIME_UNSET
                        )
                    } else {
                        MediaItemsWithStartPosition(
                            songs,
                            songs.indexOfFirst { it.mediaId.endsWith(songId) }.takeIf { it != -1 } ?: 0,
                            C.TIME_UNSET
                        )
                    }
                }

                MusicService.SPOTIFY_PLAYLIST -> {
                    val trackId = path.getOrNull(2) ?: return@future defaultResult
                    val playlistId = path.getOrNull(1) ?: return@future defaultResult
                    resolveSpotifyPlaylistForPlayback(playlistId, trackId, startPositionMs)
                        ?: defaultResult
                }

                MusicService.SEARCH -> {
                    val songId = path.getOrNull(2) ?: return@future defaultResult
                    val searchQuery = path.getOrNull(1) ?: return@future defaultResult

                    val isVoiceSearch = songId.isBlank() && searchQuery.isNotBlank()

                    if (isVoiceSearch) {
                        //Search if the voiceQuery is about a local playlist and play only the songs in that playlist
                        val localPlaylists = database.searchPlaylists(searchQuery).first()
                        val exactLocalPlaylist = localPlaylists.firstOrNull {
                            it.playlist.name.equals(searchQuery, ignoreCase = true)
                        }
                        if (exactLocalPlaylist != null) {
                            val playlistSongs = database.playlistSongs(exactLocalPlaylist.playlist.id).first()
                            if (playlistSongs.isNotEmpty()) {
                                return@future MediaItemsWithStartPosition(
                                    playlistSongs.map { it.song.toMediaItem() },
                                    0,
                                    C.TIME_UNSET
                                )
                            }
                        }
                    }

                    val searchResults = mutableListOf<Song>()
                    val limit = context.dataStore.get(AndroidAutoSearchLocalLimitKey, 75)

                    val allLocalSongs = database.searchSongsExtended(searchQuery, limit).first()
                    searchResults.addAll(allLocalSongs)
                    if (!isVoiceSearch && songId.isNotBlank() && searchResults.indexOfFirst { it.id == songId } == -1) {
                        database.song(songId).first()?.let { searchResults.add(it) }
                    }
                    
                    try {
                        val onlineResults = YouTube.search(searchQuery, YouTube.SearchFilter.FILTER_SONG)
                            .getOrNull()
                            ?.items
                            ?.filterIsInstance<SongItem>()
                            ?.filterExplicit(context.dataStore.get(HideExplicitKey, false))
                            ?.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                            ?.filter { onlineSong ->
                                !allLocalSongs.any { localSong ->
                                    localSong.id == onlineSong.id ||
                                    (localSong.song.title.equals(onlineSong.title, ignoreCase = true) &&
                                     localSong.artists.any { artist ->
                                         onlineSong.artists.any {
                                             it.name.equals(artist.name, ignoreCase = true)
                                         }
                                     })
                                }
                            } ?: emptyList()

                        onlineResults.forEach { songItem ->
                            try {
                                database.query { insert(songItem.toMediaMetadata()) }
                                database.song(songItem.id).first()?.let { newSong ->
                                    searchResults.add(newSong)
                                }
                            } catch (e: Exception) {
                            }
                        }
                    } catch (e: Exception) {
                        reportException(e)
                    }
                    
                    if (searchResults.isEmpty()) {
                        return@future defaultResult
                    }

                    val selectedSong =
                        if (isVoiceSearch) {    //Check if the voiceQuery is about a specific song
                            val snapshot: List<Song> =
                                synchronized(searchResults) { searchResults.toList() }
                            VoiceSearchMatcher.findBest(searchQuery, snapshot)
                        } else {
                            searchResults.firstOrNull { it.id == songId }
                        }

                    if(context.dataStore.get(AutoRadioQueueKey, true)) {
                        val radioQueue = YouTubeQueue.radio(selectedSong?.toMediaMetadata() ?: return@future defaultResult)
                        val radioStatus = runCatching {
                            withContext(Dispatchers.IO) {
                                radioQueue
                                    .getInitialStatus()
                                    .filterExplicit(context.dataStore.get(HideExplicitKey, false))
                                    .filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                            }
                        }.getOrNull()

                        if (radioStatus != null && radioStatus.items.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                service.adoptQueue(radioQueue, radioStatus.title, radioStatus.items.size) //Used to make the radio queue load more songs when near the end
                            }
                            return@future MediaItemsWithStartPosition(
                                radioStatus.items,
                                radioStatus.items.indexOfFirst { it.mediaId == selectedSong.id }.coerceAtLeast(0),
                                C.TIME_UNSET,
                            )
                        }
                    }

                    val items = listOf(selectedSong?.toMediaItem() ?: return@future defaultResult)
                    withContext(Dispatchers.Main) {
                        service.adoptQueue(
                            ListQueue(
                                title = selectedSong.song.title,
                                items = items,
                            ),
                            title = selectedSong.song.title,
                        )
                    }
                    MediaItemsWithStartPosition(
                        items,
                        0,
                        C.TIME_UNSET
                    )
                }

                else -> defaultResult
            }
        }

    private fun drawableUri(
        @DrawableRes id: Int,
    ) = Uri
        .Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.resources.getResourcePackageName(id))
        .appendPath(context.resources.getResourceTypeName(id))
        .appendPath(context.resources.getResourceEntryName(id))
        .build()

    private fun browsableMediaItem(
        id: String,
        title: String,
        subtitle: String?,
        iconUri: Uri?,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_MUSIC,
    ) = MediaItem
        .Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata
                .Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtist(subtitle)
                .setArtworkUri(iconUri)
                .setIsPlayable(false)
                .setIsBrowsable(true)
                .setMediaType(mediaType)
                .build(),
        ).build()

    private fun Song.toMediaItem(path: String, isPlayable: Boolean = true, isBrowsable: Boolean = false): MediaItem {
        return MediaItem
            .Builder()
            .setMediaId("$path/$id")
            .setMediaMetadata(
                 MediaMetadata
                     .Builder()
                     .setTitle(song.title)
                     .setSubtitle(artists.joinToArtistString(getArtistSeparator(context)) {
                         ArtistNameAliases.resolve(it.id, it.name)
                     })
                     .setArtist(artists.joinToArtistString(getArtistSeparator(context)) {
                         ArtistNameAliases.resolve(it.id, it.name)
                     })
                     .setArtworkUri(song.thumbnailUrl?.toUri())
                    .setIsPlayable(isPlayable)
                    .setIsBrowsable(isBrowsable)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            ).build()
    }

    // ── YouTube playlist helpers ─────────────────────────────────────────

    private suspend fun fetchYouTubePlaylistItems(): List<MediaItem> {
        return try {
            withTimeoutOrNull(YT_PLAYLISTS_TIMEOUT_MS) {
                val playlists = YouTube.library("FEmusic_liked_playlists").completed().getOrNull()
                    ?.items
                    ?.filterIsInstance<PlaylistItem>()
                    ?.filterNot { it.id == "SE" }
                    ?: emptyList()
                playlists.map { playlist ->
                    browsableMediaItem(
                        "${MusicService.YOUTUBE_PLAYLIST}/${playlist.id}",
                        playlist.title,
                        "YouTube · " + (playlist.author?.name ?: playlist.songCountText ?: ""),
                        playlist.thumbnail?.toUri(),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    )
                }
            } ?: emptyList()
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to fetch YouTube playlists for Auto")
            emptyList()
        }
    }

    // ── Spotify playlist helpers ─────────────────────────────────────────

    /** Library pins (keys like "playlist:<id>" and "spotify:<id>"), newest first. */
    private suspend fun libraryPins(): List<String> =
        context.dataStore.data.first()[com.metrolist.music.constants.LibraryPinsKey]
            ?.split("\n")?.filter { it.isNotBlank() }.orEmpty()

    private suspend fun fetchSpotifyPlaylistItems(): List<MediaItem> {
        if (!SpotifyTokenManager.ensureAuthenticated()) return emptyList()
        return try {
            val playlists = Spotify.myPlaylists(limit = 50).getOrNull()?.items ?: emptyList()
            playlists.map { playlist ->
                browsableMediaItem(
                    "${MusicService.SPOTIFY_PLAYLIST}/${playlist.id}",
                    playlist.name,
                    "Spotify" + (playlist.owner?.displayName?.let { " · $it" } ?: ""),
                    SpotifyMapper.getPlaylistThumbnail(playlist)?.toUri(),
                    MediaMetadata.MEDIA_TYPE_PLAYLIST,
                )
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to fetch Spotify playlists for Auto")
            emptyList()
        }
    }

    private suspend fun fetchSpotifyPlaylistTracks(
        parentId: String,
        playlistId: String,
    ): List<MediaItem> {
        return try {
            // Liked Songs uses a different endpoint than regular playlists
            val tracks = if (playlistId == "liked_songs") {
                val result = Spotify.likedSongs(limit = SPOTIFY_MAX_PLAYLIST_TRACKS)
                    .getOrNull() ?: return emptyList()
                result.items.map { it.track }.filter { !it.isLocal }
            } else {
                val result = Spotify.playlistTracks(playlistId, limit = SPOTIFY_MAX_PLAYLIST_TRACKS)
                    .getOrNull() ?: return emptyList()
                result.items.mapNotNull { it.track?.takeIf { t -> !t.isLocal } }
            }

            val shuffleItem = MediaItem.Builder()
                .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(context.getString(R.string.shuffle))
                        .setArtworkUri(drawableUri(R.drawable.shuffle))
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .build()
                ).build()

            listOf(shuffleItem) + tracks.map { track ->
                val thumbnail = SpotifyMapper.getTrackThumbnail(track)
                MediaItem.Builder()
                    .setMediaId("$parentId/${track.id}")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(track.name)
                            .setSubtitle(track.artists.joinToString(", ") { it.name })
                            .setArtist(track.artists.joinToString(", ") { it.name })
                            .setArtworkUri(thumbnail?.toUri())
                            .setIsPlayable(true)
                            .setIsBrowsable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                            .build()
                    ).build()
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to fetch Spotify playlist tracks for Auto")
            emptyList()
        }
    }

    private suspend fun resolveSpotifyPlaylistForPlayback(
        playlistId: String,
        trackId: String,
        startPositionMs: Long,
    ): MediaItemsWithStartPosition? {
        // Liked Songs uses a different endpoint than regular playlists
        val tracks = try {
            if (playlistId == "liked_songs") {
                Spotify.likedSongs(limit = SPOTIFY_MAX_PLAYLIST_TRACKS)
                    .getOrNull()?.items?.map { it.track }?.filter { !it.isLocal }
            } else {
                Spotify.playlistTracks(playlistId, limit = SPOTIFY_MAX_PLAYLIST_TRACKS)
                    .getOrNull()?.items?.mapNotNull { it.track?.takeIf { t -> !t.isLocal } }
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to fetch Spotify playlist for playback")
            return null
        } ?: return null
        if (tracks.isEmpty()) return null

        val isShuffle = trackId == MusicService.SHUFFLE_ACTION
        val orderedTracks = if (isShuffle) tracks.shuffled() else tracks

        val resolved = withTimeoutOrNull(SPOTIFY_RESOLVE_TIMEOUT_MS) {
            coroutineScope {
                orderedTracks.map { track ->
                    async(Dispatchers.IO) { spotifyMapper.resolveToMediaItem(track)?.let { track.id to it } }
                }.awaitAll().filterNotNull()
            }
        }

        if (resolved.isNullOrEmpty()) {
            Timber.tag(TAG).w("No Spotify tracks resolved for playlist $playlistId")
            return null
        }

        val mediaItems = resolved.map { it.second }
        val targetIndex = if (isShuffle) {
            0
        } else {
            resolved.indexOfFirst { it.first == trackId }.takeIf { it >= 0 } ?: 0
        }

        Timber.tag(TAG).d("Spotify Auto playback: resolved ${mediaItems.size}/${tracks.size} tracks")
        return MediaItemsWithStartPosition(mediaItems, targetIndex, if (isShuffle) C.TIME_UNSET else startPositionMs)
    }
}

internal fun isBrowsableMediaId(mediaId: String): Boolean =
    mediaId == MusicService.ROOT ||
        mediaId == MusicService.SONG ||
        mediaId == MusicService.ARTIST ||
        mediaId == MusicService.ALBUM ||
        mediaId == MusicService.PLAYLIST ||
        mediaId == MusicService.YOUTUBE_PLAYLIST ||
        mediaId.startsWith("${MusicService.ARTIST}/") ||
        mediaId.startsWith("${MusicService.ALBUM}/") ||
        mediaId.startsWith("${MusicService.PLAYLIST}/") ||
        mediaId.startsWith("${MusicService.YOUTUBE_PLAYLIST}/")

internal fun <T> List<T>.paginate(
    page: Int,
    pageSize: Int,
): List<T> {
    val fromIndex = (page.toLong() * pageSize).coerceAtMost(size.toLong()).toInt()
    val toIndex = (fromIndex.toLong() + pageSize).coerceAtMost(size.toLong()).toInt()
    return subList(fromIndex, toIndex)
}

internal const val MAX_ANDROID_AUTO_PAGE_SIZE = 500

internal data class AndroidAutoPageRequest(
    val offset: Int,
    val limit: Int,
) {
    fun afterLeadingItems(count: Int): AndroidAutoPageRequest {
        val leadingItemsOnPage = (count - offset).coerceIn(0, limit)
        return AndroidAutoPageRequest(
            offset = (offset - count).coerceAtLeast(0),
            limit = limit - leadingItemsOnPage,
        )
    }
}

internal fun androidAutoPageRequest(
    page: Int,
    pageSize: Int,
): AndroidAutoPageRequest {
    val safePage = page.coerceAtLeast(0)
    val safePageSize = pageSize.coerceAtLeast(0)
    val effectivePageSize = safePageSize.coerceAtMost(MAX_ANDROID_AUTO_PAGE_SIZE)
    return AndroidAutoPageRequest(
        offset = (safePage.toLong() * effectivePageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        limit = effectivePageSize,
    )
}
