# DOWNLOAD-EXPORT-HYGIENE

Owner: Claude · Status: released 0.9.2.124 (PR #47) · Issues disabled → temporary ID

Two export-folder fixes after the owner reported stale folders left behind by a remove+re-download, plus individual songs landing loose in the export root.

1. Songs downloaded on their own (no playlist folder) now export into a single **Songs** folder (was "No Playlist" / export root). DownloadExporter.request default → SONGS_FOLDER.
2. removePlaylistDownload / cancelPlaylist now delete the **exported** audio files too — previously only the Media3 cache copy was removed, leaving the .m4a copies and their folders in the Music folder. New DownloadExporter.removeExport(songId) (deletes tracked copies via tree document URI, clears copies/targets/source keys) + pruneEmptyFolders() (drops now-empty playlist subfolders); DownloadManagementViewModel.removeMembers calls both.

Not retroactive: folders/files already on disk from before this change aren't removed (use the Local files delete feature or a file manager).

Files: playback/DownloadExporter.kt; viewmodels/DownloadManagementViewModel.kt; test/playback/PlaylistExportTest.kt (updated for Songs behaviour + removeExport coverage; prune not unit-tested — mock SAF provider can't emulate nested-folder queries). No schema change.
