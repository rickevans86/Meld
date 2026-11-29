/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.metrolist.music.localfiles.LocalMusicFolders
import androidx.media3.exoplayer.offline.Download
import androidx.navigation.NavController
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.imageLoader
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.DownloadExportFolderKey
import com.metrolist.music.constants.DownloadPlaylistFoldersKey
import com.metrolist.music.constants.EnableSongCacheKey
import com.metrolist.music.constants.MaxImageCacheSizeKey
import com.metrolist.music.constants.MaxSongCacheSizeKey
import com.metrolist.music.constants.PreCacheOnlyWifiKey
import com.metrolist.music.constants.PreCacheTracksKey
import com.metrolist.music.extensions.tryOrNull
import com.metrolist.music.ui.component.ActionPromptDialog
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import android.text.format.Formatter
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalCoilApi::class, ExperimentalMaterial3Api::class, DelicateCoilApi::class)
@Composable
fun StorageSettings(
    navController: NavController
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val imageDiskCache = context.imageLoader.diskCache ?: return
    val playerCache = LocalPlayerConnection.current?.service?.playerCache ?: return
    val downloadCache = LocalPlayerConnection.current?.service?.downloadCache ?: return

    val coroutineScope = rememberCoroutineScope()
    val songCacheString = stringResource(R.string.song_cache).lowercase()
    val imageCacheString = stringResource(R.string.image_cache).lowercase()
    val (maxImageCacheSize, onMaxImageCacheSizeChange) = rememberPreference(
        key = MaxImageCacheSizeKey,
        defaultValue = 512
    )
    val (maxSongCacheSize, onMaxSongCacheSizeChange) = rememberPreference(
        key = MaxSongCacheSizeKey,
        defaultValue = 1024
    )
    val (enableSongCache, onEnableSongCacheChange) = rememberPreference(
        key = EnableSongCacheKey,
        defaultValue = true
    )
    val (preCacheTracks, onPreCacheTracksChange) = rememberPreference(
        key = PreCacheTracksKey,
        defaultValue = 0
    )
    val (preCacheOnlyWifi, onPreCacheOnlyWifiChange) = rememberPreference(
        key = PreCacheOnlyWifiKey,
        defaultValue = true
    )

    val downloadUtil = LocalPlayerConnection.current?.service?.downloadUtil
    val (downloadFolder, onDownloadFolderChange) = rememberPreference(
        key = DownloadExportFolderKey,
        defaultValue = ""
    )
    var savingDownloads by remember { mutableStateOf(false) }
    val (playlistFolders, onPlaylistFoldersChange) = rememberPreference(
        key = DownloadPlaylistFoldersKey,
        defaultValue = true
    )
    val (downloadWifiOnly, onDownloadWifiOnlyChange) = rememberPreference(
        key = com.metrolist.music.constants.DownloadWifiOnlyKey,
        defaultValue = false
    )
    val (maxParallelDownloads, onMaxParallelDownloadsChange) = rememberPreference(
        key = com.metrolist.music.constants.MaxParallelDownloadsKey,
        defaultValue = 5
    )
    val (downloadQueuePaused, onDownloadQueuePausedChange) = rememberPreference(
        key = com.metrolist.music.constants.DownloadQueuePausedKey,
        defaultValue = false
    )
    val maxParallelChoices = listOf(1, 2, 3, 4, 5, 6, 8, 10)
    var showMaxParallelDialog by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val granted = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }.isSuccess
        if (!granted) {
            Toast.makeText(context, R.string.download_folder_failed, Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        if (downloadFolder.isNotBlank() && downloadFolder != uri.toString()) {
            runCatching { context.contentResolver.releasePersistableUriPermission(downloadFolder.toUri(), flags) }
        }
        onDownloadFolderChange(uri.toString())
        Toast.makeText(
            context,
            context.getString(R.string.download_folder_set, downloadFolderLabel(context, uri.toString())),
            Toast.LENGTH_LONG,
        ).show()
    }

    var clearDownloads by remember { mutableStateOf(false) }
    var clearCacheDialog by remember { mutableStateOf(false) }
    var clearImageCacheDialog by remember { mutableStateOf(false) }

    // State for the confirmation dialog
    var showCacheWarningDialog by remember { mutableStateOf(false) }
    var cacheType by remember { mutableStateOf("") }
    var cacheUsage by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var onConfirmAction by remember { mutableStateOf<() -> Unit>({}) }

    var imageCacheSize by remember {
        androidx.compose.runtime.mutableLongStateOf(imageDiskCache.size)
    }
    var playerCacheSize by remember {
        androidx.compose.runtime.mutableLongStateOf(tryOrNull { playerCache.cacheSpace } ?: 0)
    }
    var downloadCacheSize by remember {
        mutableLongStateOf(tryOrNull { downloadCache.cacheSpace } ?: 0)
    }
    val imageCacheProgress by animateFloatAsState(
        targetValue =
            (imageCacheSize.toFloat() / (maxImageCacheSize * 1024 * 1024L)).coerceIn(
                0f,
                1f,
            ),
        label = "imageCacheProgress",
    )
    val playerCacheProgress by animateFloatAsState(
        targetValue =
            (playerCacheSize.toFloat() / (maxSongCacheSize * 1024 * 1024L)).coerceIn(
                0f,
                1f,
            ),
        label = "playerCacheProgress",
    )

    LaunchedEffect(maxImageCacheSize) {
        SingletonImageLoader.reset()
        if (maxImageCacheSize == 0) {
            coroutineScope.launch(Dispatchers.IO) {
                imageDiskCache.clear()
            }
        }
    }
    LaunchedEffect(maxSongCacheSize) {
        if (maxSongCacheSize == 0) {
            coroutineScope.launch(Dispatchers.IO) {
                playerCache.keys.forEach { key ->
                    playerCache.removeResource(key)
                }
            }
        }
    }

    LaunchedEffect(imageDiskCache) {
        while (isActive) {
            delay(500)
            imageCacheSize = imageDiskCache.size
        }
    }
    LaunchedEffect(playerCache) {
        while (isActive) {
            delay(500)
            playerCacheSize = tryOrNull { playerCache.cacheSpace } ?: 0
        }
    }
    LaunchedEffect(downloadCache) {
        while (isActive) {
            delay(500)
            downloadCacheSize = tryOrNull { downloadCache.cacheSpace } ?: 0
        }
    }

    if (clearDownloads) {
        ActionPromptDialog(
            title = stringResource(R.string.clear_all_downloads),
            onDismiss = { clearDownloads = false },
            onConfirm = {
                coroutineScope.launch(Dispatchers.IO) {
                    downloadCache.keys.forEach { key ->
                        downloadCache.removeResource(key)
                    }
                }
                clearDownloads = false
            },
            onCancel = { clearDownloads = false },
            content = {
                Text(text = stringResource(R.string.clear_downloads_dialog))
            },
        )
    }
    if (clearCacheDialog) {
        ActionPromptDialog(
            title = stringResource(R.string.clear_song_cache),
            onDismiss = { clearCacheDialog = false },
            onConfirm = {
                coroutineScope.launch(Dispatchers.IO) {
                    playerCache.keys.forEach { key ->
                        playerCache.removeResource(key)
                    }
                }
                clearCacheDialog = false
            },
            onCancel = { clearCacheDialog = false },
            content = {
                Text(text = stringResource(R.string.clear_song_cache_dialog))
            },
        )
    }
    if (clearImageCacheDialog) {
        ActionPromptDialog(
            title = stringResource(R.string.clear_image_cache),
            onDismiss = { clearImageCacheDialog = false },
            onConfirm = {
                coroutineScope.launch(Dispatchers.IO) {
                    val urlsToPreserve = mutableSetOf<String>()
                    val downloadedSongs =
                        try {
                            database.downloadedSongsByNameAsc().first()
                        } catch (e: Exception) {
                            emptyList()
                        }
                    downloadedSongs.forEach { song ->
                        song.song.thumbnailUrl?.let { urlsToPreserve.add(it.encodeUtf8().sha256().hex()) }
                        song.album?.thumbnailUrl?.let { urlsToPreserve.add(it.encodeUtf8().sha256().hex()) }
                    }
                    val directory = imageDiskCache.directory.toFile()
                    if (directory.exists() && directory.isDirectory) {
                        directory.listFiles()?.forEach { file ->
                            if (file.isFile && !file.name.startsWith("journal")) {
                                val isPreserved = urlsToPreserve.any { hash -> file.name.startsWith(hash) }
                                if (!isPreserved) {
                                    file.delete()
                                }
                            }
                        }
                    }
                    imageDiskCache.clear()
                }
                clearImageCacheDialog = false
            },
            onCancel = { clearImageCacheDialog = false },
            content = {
                Text(text = stringResource(R.string.clear_image_cache_dialog))
            },
        )
    }

    // Confirmation Dialog
    if (showCacheWarningDialog) {
        AlertDialog(
            onDismissRequest = { showCacheWarningDialog = false },
            title = { Text(stringResource(R.string.cache_size_warning_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.cache_size_warning_message,
                        Formatter.formatShortFileSize(context, cacheUsage),
                        cacheType,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfirmAction()
                        showCacheWarningDialog = false
                    },
                ) {
                    Text(
                        stringResource(R.string.cache_size_warning_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showCacheWarningDialog = false }) {
                    Text(stringResource(id = android.R.string.cancel))
                }
            },
        )
    }

    if (showMaxParallelDialog) {
        AlertDialog(
            onDismissRequest = { showMaxParallelDialog = false },
            title = { Text(stringResource(R.string.max_parallel_downloads)) },
            text = {
                Column {
                    maxParallelChoices.forEach { n ->
                        TextButton(
                            onClick = {
                                onMaxParallelDownloadsChange(n)
                                showMaxParallelDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = n.toString(),
                                color = if (n == maxParallelDownloads) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                            if (n == maxParallelDownloads) {
                                Icon(
                                    painter = painterResource(R.drawable.check),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMaxParallelDialog = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    Column(
        Modifier
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                ),
            ).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(
            Modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Top,
                ),
            ),
        )
        Material3SettingsGroup(
            title = stringResource(R.string.storage_and_downloads),
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.wifi_proxy),
                        title = { Text(stringResource(R.string.download_wifi_only)) },
                        description = { Text(stringResource(R.string.download_wifi_only_desc)) },
                        trailingContent = {
                            Switch(
                                checked = downloadWifiOnly,
                                onCheckedChange = onDownloadWifiOnlyChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (downloadWifiOnly) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onDownloadWifiOnlyChange(!downloadWifiOnly) }
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.tune),
                        title = { Text(stringResource(R.string.max_parallel_downloads)) },
                        description = {
                            Text(
                                text = stringResource(
                                    R.string.max_parallel_downloads_desc,
                                    maxParallelDownloads,
                                ),
                            )
                        },
                        onClick = { showMaxParallelDialog = true },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(
                            if (downloadQueuePaused) R.drawable.play else R.drawable.pause
                        ),
                        title = { Text(stringResource(R.string.pause_download_queue)) },
                        description = { Text(stringResource(R.string.pause_download_queue_desc)) },
                        trailingContent = {
                            Switch(
                                checked = downloadQueuePaused,
                                onCheckedChange = onDownloadQueuePausedChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (downloadQueuePaused) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onDownloadQueuePausedChange(!downloadQueuePaused) },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.queue_music),
                        title = { Text(stringResource(R.string.manage_download_queue)) },
                        description = { Text(stringResource(R.string.manage_download_queue_desc)) },
                        onClick = { navController.navigate("settings/download_queue") },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.sync),
                        title = { Text(stringResource(R.string.rebuild_downloads)) },
                        description = { Text(stringResource(R.string.rebuild_downloads_desc)) },
                        onClick = {
                            downloadUtil?.let { util ->
                                coroutineScope.launch {
                                    val requeued = util.rescanDownloads()
                                    Toast.makeText(
                                        context,
                                        if (requeued > 0) {
                                            context.getString(R.string.rebuild_downloads_result, requeued)
                                        } else {
                                            context.getString(R.string.rebuild_downloads_none)
                                        },
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.storage),
                        title = { Text(stringResource(R.string.downloaded_songs)) },
                        description = {
                            Text(text = Formatter.formatShortFileSize(context, downloadCacheSize))
                        },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.clear_all),
                        title = { Text(stringResource(R.string.clear_all_downloads)) },
                        onClick = {
                            clearDownloads = true
                        },
                    ),
                ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.local_files),
            items = listOf(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.folder),
                    title = { Text(stringResource(R.string.music_folders)) },
                    description = { Text(stringResource(R.string.music_folders_desc)) },
                    onClick = { navController.navigate("settings/local_folders") },
                ),
            ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.download_folder_section),
            items = listOfNotNull(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.folder),
                    title = { Text(stringResource(R.string.download_folder)) },
                    description = {
                        Column {
                            Text(
                                if (downloadFolder.isBlank()) {
                                    stringResource(R.string.download_folder_off)
                                } else {
                                    downloadFolderLabel(context, downloadFolder)
                                }
                            )
                            if (downloadFolder.isNotBlank() && !LocalMusicFolders.hasAccess(context, downloadFolder)) {
                                Text(
                                    text = stringResource(R.string.download_folder_access_lost),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                    onClick = {
                        folderPicker.launch(downloadFolder.takeIf { it.isNotBlank() }?.toUri())
                    },
                ),
                if (downloadFolder.isNotBlank()) {
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.queue_music),
                        title = { Text(stringResource(R.string.download_folder_by_playlist)) },
                        description = { Text(stringResource(R.string.download_folder_by_playlist_desc)) },
                        trailingContent = {
                            Switch(
                                checked = playlistFolders,
                                onCheckedChange = onPlaylistFoldersChange,
                            )
                        },
                        onClick = { onPlaylistFoldersChange(!playlistFolders) },
                    )
                } else null,
                if (downloadFolder.isNotBlank() && downloadUtil != null) {
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.download),
                        title = {
                            Text(
                                stringResource(
                                    if (savingDownloads) R.string.download_folder_saving
                                    else R.string.download_folder_save_existing
                                )
                            )
                        },
                        enabled = !savingDownloads,
                        onClick = {
                            savingDownloads = true
                            coroutineScope.launch {
                                val ids = downloadUtil.downloads.value
                                    .filterValues { it.state == Download.STATE_COMPLETED }
                                    .keys
                                val saved = downloadUtil.exporter.exportAll(ids)
                                savingDownloads = false
                                Toast.makeText(
                                    context,
                                    context.resources.getQuantityString(R.plurals.download_folder_saved, saved, saved),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        },
                    )
                } else null,
                if (downloadFolder.isNotBlank()) {
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.close),
                        title = { Text(stringResource(R.string.download_folder_stop)) },
                        description = { Text(stringResource(R.string.download_folder_stop_desc)) },
                        onClick = {
                            runCatching {
                                context.contentResolver.releasePersistableUriPermission(
                                    downloadFolder.toUri(),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                )
                            }
                            onDownloadFolderChange("")
                        },
                    )
                } else null,
            ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.song_cache),
            items = listOf(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.cached),
                    title = { Text(stringResource(R.string.enable_song_cache)) },
                    description = { Text(stringResource(R.string.enable_song_cache_desc)) },
                    trailingContent = {
                        Switch(
                            checked = enableSongCache,
                            onCheckedChange = onEnableSongCacheChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (enableSongCache) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onEnableSongCacheChange(!enableSongCache) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.cached),
                    title = { Text(stringResource(R.string.max_song_cache_size)) },
                    enabled = enableSongCache,
                    description = {
                        val songCacheValues =
                            remember { listOf(0, 128, 256, 512, 1024, 2048, 4096, 8192, -1) }
                        Column {
                            Text(
                                text = when (maxSongCacheSize) {
                                    0 -> stringResource(R.string.disable)
                                    -1 -> stringResource(R.string.unlimited)
                                    else -> Formatter.formatShortFileSize(context, maxSongCacheSize * 1024 * 1024L)
                                }
                            )
                            Slider(
                                value = songCacheValues.indexOf(maxSongCacheSize).toFloat(),
                                enabled = enableSongCache,
                                onValueChange = {
                                    val newValue = songCacheValues[it.roundToInt()]
                                    val newLimitInBytes = if (newValue == -1) {
                                        Long.MAX_VALUE
                                    } else {
                                        newValue * 1024 * 1024L
                                    }

                                        if (newLimitInBytes < playerCacheSize) {
                                            cacheUsage = playerCacheSize
                                            cacheType = songCacheString
                                            onConfirmAction = { onMaxSongCacheSizeChange(newValue) }
                                            showCacheWarningDialog = true
                                        } else {
                                            onMaxSongCacheSizeChange(newValue)
                                        }
                                    },
                                    steps = songCacheValues.size - 2,
                                    valueRange = 0f..(songCacheValues.size - 1).toFloat(),
                                )
                                LinearProgressIndicator(
                                    progress = { playerCacheProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                    strokeCap = StrokeCap.Round,
                                )
                                Spacer(modifier = Modifier.padding(2.dp))
                                Text(
                                    text =
                                        if (maxSongCacheSize == -1) {
                                            Formatter.formatShortFileSize(context, playerCacheSize)
                                        } else {
                                            "${Formatter.formatShortFileSize(context, playerCacheSize)} / ${
                                                Formatter.formatShortFileSize(context, 
                                                    maxSongCacheSize * 1024 * 1024L,
                                                )
                                            }"
                                        },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.clear_all),
                        title = { Text(stringResource(R.string.clear_song_cache)) },
                        onClick = {
                            clearCacheDialog = true
                        },
                    ),
                ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.pre_cache),
            items = listOf(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.offline),
                    title = { Text(stringResource(R.string.pre_cache_tracks)) },
                    enabled = enableSongCache,
                    description = {
                        val preCacheValues = remember { listOf(0, 3, 5, 10, 20) }
                        Column {
                            Text(
                                text = stringResource(R.string.pre_cache_tracks_desc),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(modifier = Modifier.padding(4.dp))
                            Text(
                                text = when (preCacheTracks) {
                                    0 -> stringResource(R.string.pre_cache_off)
                                    else -> stringResource(R.string.pre_cache_count, preCacheTracks)
                                }
                            )
                            Slider(
                                value = preCacheValues.indexOf(preCacheTracks).toFloat(),
                                enabled = enableSongCache,
                                onValueChange = {
                                    onPreCacheTracksChange(preCacheValues[it.roundToInt()])
                                },
                                steps = preCacheValues.size - 2,
                                valueRange = 0f..(preCacheValues.size - 1).toFloat(),
                            )
                        }
                    },
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.wifi_proxy),
                    title = { Text(stringResource(R.string.pre_cache_only_wifi)) },
                    enabled = enableSongCache && preCacheTracks > 0,
                    description = { Text(stringResource(R.string.pre_cache_only_wifi_desc)) },
                    trailingContent = {
                        Switch(
                            checked = preCacheOnlyWifi,
                            onCheckedChange = onPreCacheOnlyWifiChange,
                            enabled = enableSongCache && preCacheTracks > 0,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (preCacheOnlyWifi) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onPreCacheOnlyWifiChange(!preCacheOnlyWifi) }
                ),
            ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.image_cache),
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.manage_search),
                        title = { Text(stringResource(R.string.max_image_cache_size)) },
                        description = {
                            val imageCacheValues =
                                remember { listOf(0, 128, 256, 512, 1024, 2048, 4096, 8192) }
                            Column {
                                Text(
                                    text =
                                        when (maxImageCacheSize) {
                                            0 -> stringResource(R.string.disable)
                                            else -> Formatter.formatShortFileSize(context, maxImageCacheSize * 1024 * 1024L)
                                        },
                                )
                                Slider(
                                    value = imageCacheValues.indexOf(maxImageCacheSize).toFloat(),
                                    onValueChange = {
                                        val newValue = imageCacheValues[it.roundToInt()]
                                        val newLimitInBytes = newValue * 1024 * 1024L

                                        if (newLimitInBytes < imageCacheSize) {
                                            cacheUsage = imageCacheSize
                                            cacheType = imageCacheString
                                            onConfirmAction = { onMaxImageCacheSizeChange(newValue) }
                                            showCacheWarningDialog = true
                                        } else {
                                            onMaxImageCacheSizeChange(newValue)
                                        }
                                    },
                                    steps = imageCacheValues.size - 2,
                                    valueRange = 0f..(imageCacheValues.size - 1).toFloat(),
                                )
                                LinearProgressIndicator(
                                    progress = { imageCacheProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                    strokeCap = StrokeCap.Round,
                                )
                                Spacer(modifier = Modifier.padding(2.dp))
                                Text(
                                    text = "${Formatter.formatShortFileSize(context, imageCacheSize)} / ${
                                        Formatter.formatShortFileSize(context, 
                                            maxImageCacheSize * 1024 * 1024L,
                                        )
                                    }",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.clear_all),
                        title = { Text(stringResource(R.string.clear_image_cache)) },
                        onClick = {
                            clearImageCacheDialog = true
                        },
                    ),
                ),
        )
    }

    TopAppBar(
        title = { Text(stringResource(R.string.storage_and_downloads)) },
        navigationIcon = {
            IconButton(
                onClick = navController::navigateUp,
                onLongClick = navController::backToMain,
            ) {
                Icon(
                    painterResource(R.drawable.arrow_back),
                    contentDescription = null,
                )
            }
        },
    )
}

private fun downloadFolderLabel(context: Context, uriString: String): String =
    runCatching {
        val documentId = DocumentsContract.getTreeDocumentId(uriString.toUri())
        val path = documentId.substringAfter(':', "")
        val volume = documentId.substringBefore(':')
        when {
            path.isNotEmpty() -> path
            volume == "primary" -> context.getString(R.string.local_files_storage_root)
            else -> volume
        }
    }.getOrDefault(uriString)
