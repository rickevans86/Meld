/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.library.local

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.CONTENT_TYPE_HEADER
import com.metrolist.music.constants.CONTENT_TYPE_SONG
import com.metrolist.music.constants.ListThumbnailSize
import com.metrolist.music.constants.LocalFilesFolderViewKey
import com.metrolist.music.constants.SongSortDescendingKey
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.constants.SongSortTypeKey
import com.metrolist.music.constants.ThumbnailCornerRadius
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.ui.component.DraggableScrollbar
import com.metrolist.music.ui.component.HideOnScrollFAB
import com.metrolist.music.ui.component.ListItem
import com.metrolist.music.ui.component.LocalMenuState
import com.metrolist.music.ui.component.SongListItem
import com.metrolist.music.ui.component.SortHeader
import com.metrolist.music.ui.menu.SongMenu
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import com.metrolist.music.viewmodels.LocalFilesViewModel
import com.metrolist.music.viewmodels.LocalFolder

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LocalFilesScreen(
    navController: NavController,
    filterContent: @Composable () -> Unit,
    viewModel: LocalFilesViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val menuState = LocalMenuState.current
    val playerConnection = LocalPlayerConnection.current ?: return
    val isPlaying by playerConnection.isEffectivelyPlaying.collectAsState()
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()

    // One copy per song in the all-songs list; folder view still shows every file
    val songs by viewModel.uniqueSongs.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()

    val (sortType, onSortTypeChange) = rememberEnumPreference(SongSortTypeKey, SongSortType.CREATE_DATE)
    val (sortDescending, onSortDescendingChange) = rememberPreference(SongSortDescendingKey, true)

    val permissionToRequest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, permissionToRequest) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (granted) viewModel.scanLocalFiles()
    }

    val lazyListState = rememberLazyListState()

    // Deleting local files from the device: holds what to delete and its label for the confirm dialog
    var deleteTargetSongs by remember { mutableStateOf<List<Song>?>(null) }
    var deleteTargetLabel by remember { mutableStateOf("") }
    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            viewModel.confirmPendingDelete()
        } else {
            viewModel.cancelPendingDelete()
        }
    }

    val folders by viewModel.folders.collectAsState()
    var folderView by rememberPreference(LocalFilesFolderViewKey, false)
    var openFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    val openFolder = if (folderView) folders.find { it.path == openFolderPath } else null
    // Typed in the top-bar search on the Local files tab: shows matching songs from every folder
    val query = com.metrolist.music.ui.component.rememberPageSearchQuery("local_files")
    val searching = query.isNotBlank()
    val showFolderList = folderView && openFolder == null && !searching
    val visibleSongs = if (searching) {
        songs.filter { song ->
            com.metrolist.music.ui.component.matchesSearch(
                query,
                song.song.title,
                song.artists.joinToString { it.name },
                song.album?.title,
            )
        }
    } else {
        openFolder?.songs ?: songs
    }
    val queueTitle = openFolder?.let { folderDisplayName(it) } ?: stringResource(R.string.local_files)

    Box(modifier = Modifier.fillMaxSize()) {
        if (!hasPermission) {
            LazyColumn(
                contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues(),
            ) {
                item(key = "filter", contentType = CONTENT_TYPE_HEADER) { filterContent() }
                item(key = "permission") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.music_note),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                        Text(
                            text = stringResource(R.string.local_files_permission_required),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                        Button(onClick = { permissionLauncher.launch(permissionToRequest) }) {
                            Text(stringResource(R.string.grant_permission))
                        }
                    }
                }
            }
        } else {
            LaunchedEffect(Unit) { viewModel.loadFolders() }
            LaunchedEffect(folderView, openFolderPath) { lazyListState.scrollToItem(0) }
            BackHandler(enabled = folderView && openFolderPath != null) { openFolderPath = null }

            LazyColumn(
                state = lazyListState,
                contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues(),
            ) {
                item(key = "filter", contentType = CONTENT_TYPE_HEADER) { filterContent() }

                item(key = "local_header", contentType = CONTENT_TYPE_HEADER) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 4.dp),
                    ) {
                        Spacer(Modifier.width(12.dp))
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.width(24.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.scanning_local_files),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            IconButton(onClick = { viewModel.scanLocalFiles() }) {
                                Icon(
                                    painter = painterResource(R.drawable.refresh),
                                    contentDescription = stringResource(R.string.scan_local_files)
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { navController.navigate("settings/local_folders") }) {
                            Icon(
                                painter = painterResource(R.drawable.tune),
                                contentDescription = stringResource(R.string.music_folders),
                            )
                        }
                        IconButton(
                            onClick = {
                                folderView = !folderView
                                openFolderPath = null
                            },
                        ) {
                            Icon(
                                painter = painterResource(if (folderView) R.drawable.list else R.drawable.folder),
                                contentDescription = stringResource(
                                    if (folderView) R.string.local_files_show_songs else R.string.local_files_show_folders
                                ),
                            )
                        }
                    }
                }

                if (openFolder != null) {
                    item(key = "folder_title", contentType = CONTENT_TYPE_HEADER) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                        ) {
                            IconButton(onClick = { openFolderPath = null }) {
                                Icon(
                                    painter = painterResource(R.drawable.arrow_back),
                                    contentDescription = stringResource(R.string.local_files_back_to_folders),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folderDisplayName(openFolder),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (openFolder.path.contains('/')) {
                                    Text(
                                        text = openFolder.path,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "header", contentType = CONTENT_TYPE_HEADER) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) {
                        if (!showFolderList) {
                            SortHeader(
                                sortType = sortType,
                                sortDescending = sortDescending,
                                onSortTypeChange = onSortTypeChange,
                                onSortDescendingChange = onSortDescendingChange,
                                sortTypeText = { type ->
                                    when (type) {
                                        SongSortType.CREATE_DATE -> R.string.sort_by_create_date
                                        SongSortType.NAME -> R.string.sort_by_name
                                        SongSortType.ARTIST -> R.string.sort_by_artist
                                        SongSortType.PLAY_TIME -> R.string.sort_by_play_time
                                    }
                                },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = if (showFolderList) {
                                pluralStringResource(R.plurals.n_local_folder, folders.size, folders.size)
                            } else {
                                pluralStringResource(R.plurals.n_local_file, visibleSongs.size, visibleSongs.size)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }

                if (songs.isEmpty() && !isScanning) {
                    item(key = "empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.local_files_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (showFolderList) {
                    items(
                        items = folders,
                        key = { "folder:${it.path}" },
                    ) { folder ->
                        val parent = folder.path.substringBeforeLast('/', "")
                        val count = pluralStringResource(R.plurals.n_local_file, folder.songs.size, folder.songs.size)
                        val folderName = folderDisplayName(folder)
                        var folderMenuExpanded by remember { mutableStateOf(false) }
                        ListItem(
                            title = folderName,
                            subtitle = if (parent.isEmpty()) count else "$count • $parent",
                            thumbnailContent = {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(ListThumbnailSize)
                                        .clip(RoundedCornerShape(ThumbnailCornerRadius))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.folder),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box {
                                        IconButton(onClick = { folderMenuExpanded = true }) {
                                            Icon(
                                                painter = painterResource(R.drawable.more_vert),
                                                contentDescription = null,
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = folderMenuExpanded,
                                            onDismissRequest = { folderMenuExpanded = false },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.delete_folder_from_device)) },
                                                leadingIcon = {
                                                    Icon(
                                                        painter = painterResource(R.drawable.delete),
                                                        contentDescription = null,
                                                    )
                                                },
                                                onClick = {
                                                    folderMenuExpanded = false
                                                    deleteTargetLabel = folderName
                                                    deleteTargetSongs = folder.songs
                                                },
                                            )
                                        }
                                    }
                                    Icon(
                                        painter = painterResource(R.drawable.navigate_next),
                                        contentDescription = null,
                                        modifier = Modifier.padding(end = 12.dp),
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { openFolderPath = folder.path }
                                .animateItem(),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = visibleSongs,
                        key = { _, item -> item.song.id },
                        contentType = { _, _ -> CONTENT_TYPE_SONG },
                    ) { index, song ->
                        SongListItem(
                            song = song,
                            isActive = song.id == mediaMetadata?.id,
                            isPlaying = isPlaying,
                            showLikedIcon = true,
                            trailingContent = {
                                IconButton(
                                    onClick = {
                                        menuState.show {
                                            SongMenu(
                                                originalSong = song,
                                                onDismiss = menuState::dismiss,
                                                onDeleteFromDevice = {
                                                    deleteTargetLabel = song.song.title
                                                    deleteTargetSongs = listOf(song)
                                                },
                                            )
                                        }
                                    },
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.more_vert),
                                        contentDescription = null,
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (song.id == mediaMetadata?.id) {
                                        playerConnection.togglePlayPause()
                                    } else {
                                        playerConnection.playQueue(
                                            ListQueue(
                                                title = queueTitle,
                                                items = visibleSongs.map { it.toMediaItem() },
                                                startIndex = index,
                                            ),
                                        )
                                    }
                                }
                                .animateItem(),
                        )
                    }
                }
            }

            DraggableScrollbar(
                modifier = Modifier
                    .padding(LocalPlayerAwareWindowInsets.current.asPaddingValues())
                    .align(Alignment.CenterEnd),
                scrollState = lazyListState,
                headerItems = if (openFolder != null) 4 else 3,
            )

            HideOnScrollFAB(
                visible = !showFolderList && visibleSongs.isNotEmpty(),
                lazyListState = lazyListState,
                icon = R.drawable.shuffle,
                onClick = {
                    playerConnection.playQueue(
                        ListQueue(
                            title = queueTitle,
                            items = visibleSongs.shuffled().map { it.toMediaItem() },
                        ),
                    )
                },
            )
        }
    }

    deleteTargetSongs?.let { targetSongs ->
        AlertDialog(
            onDismissRequest = { deleteTargetSongs = null },
            title = { Text(stringResource(R.string.delete_from_device)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.delete_from_device_confirm,
                        targetSongs.size,
                        targetSongs.size,
                        deleteTargetLabel,
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteTargetSongs = null
                        val sender = viewModel.deleteFromDevice(targetSongs)
                        if (sender != null) {
                            deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                        }
                    },
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetSongs = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun folderDisplayName(folder: LocalFolder): String =
    folder.name.ifEmpty { stringResource(R.string.local_files_storage_root) }
