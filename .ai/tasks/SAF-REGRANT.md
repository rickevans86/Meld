# SAF-REGRANT

## Implementation — SAF-REGRANT, Claude, 2026-11-30

Owner, after reinstalling and restoring a backup: (a) a local file failed to play with SecurityException "Permission Denial ... requires ACTION_OPEN_DOCUMENT" for a local:doc: id; (b) songs show downloaded but aren't in the download folder. Root cause for both: Storage Access Framework persisted URI permissions are per-install and are lost on reinstall, while the stored tree URIs survive (backup restores DataStore prefs incl. LocalMusicAddedFoldersKey and DownloadExportFolderKey). So picked music folders (local:doc playback = read) and the export folder (DownloadExporter = write) are listed but no longer accessible; exports fail silently and local:doc playback throws.

Fix (no automated re-grant is possible — Android requires the user to re-pick):
- localfiles/LocalMusicFolders.kt: `hasAccess(context, treeUri)` — true iff a persisted read permission is still held (contentResolver.persistedUriPermissions).
- ui/screens/settings/LocalMusicFoldersSettings.kt: each added folder now shows a lost-access warning (red folder icon + text) and a "Re-grant access" button that launches the existing OpenDocumentTree picker with the folder as the initial URI; re-picking re-takes the persistable permission and rescans. local:doc ids are stable within the same tree, so they resolve again after re-grant.
- ui/screens/settings/StorageSettings.kt: the Download folder item shows a lost-access warning when set but inaccessible, and tapping it launches the picker initialised to that folder (re-pick re-grants write; existing "Save existing downloads to folder" then re-exports). Owner already used this manual path successfully.
- strings: music_folders_access_lost, music_folders_regrant, download_folder_access_lost.

No schema/app-version/signing/dependency change. Validation: no local Android SDK; relying on PR CI (build/lint/tests). Physical check: with a folder showing "access lost", Re-grant → re-pick restores playback/export.

Branch local-saf-regrant off main 1a6a9944. PR for CI. Not merged/released — awaiting owner. AI: Claude. Issues disabled → temporary task ID.
