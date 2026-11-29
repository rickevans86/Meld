# DOWNLOAD-LOCAL-HOUSEKEEPING

## Implementation — DOWNLOAD-LOCAL-HOUSEKEEPING, Claude, 2026-11-30

Two owner-reported issues handled together (both download/local-file housekeeping).

### Rebuild downloads (restore after reinstall + backup restore)
Backup copies the whole Room DB (song table incl. dateDownload/isDownloaded), but the Media3 downloadCache lives in internal storage and is wiped on reinstall. So after restore the DB marks songs downloaded while the offline files are gone, and the download queue/offline playback don't match.
- db/DatabaseDao.kt: `songsMarkedForDownload()` = SELECT * FROM song WHERE dateDownload IS NOT NULL (read-only; no schema change).
- playback/DownloadUtil.kt: `suspend fun rescanDownloads(): Int` — re-queues each marked song whose Media3 state isn't COMPLETED/DOWNLOADING/QUEUED/RESTARTING via download(song); returns count.
- ui/screens/settings/StorageSettings.kt: "Rebuild downloads" item in the Storage/Download group → calls rescanDownloads() on the player's downloadUtil and toasts the count (or "all present").
- strings: rebuild_downloads[_desc/_result/_none].

### Stale Local files entries
Owner saw folders/files in the Local files browser that no longer exist on disk (e.g. "YouTube - Infinity Videos"/"MusicOld" with 1 file each) — the media index (MediaStore) keeps a row after an external delete, and such a stale row can still open a descriptor, so LocalMusicFolders.localAudioStillExists didn't catch them.
- localfiles/LocalMusicFolders.kt refreshIndex: also verify the real file exists on disk (reconstruct absolute path = storageRoot/relativePath/displayName on Q+, DATA pre-Q; File(path).exists()) before including a row. Stale rows are dropped, so the folder disappears from the browser on the next refresh (the folders list is derived from the index).

No schema/app-version/signing/dependency change. Validation: no local Android SDK in Claude's workspace; relying on PR CI (build/lint/tests). Physical check: after a restore, Rebuild downloads re-queues the missing songs; deleting an exported folder then refreshing Local files drops it.

Branch download-local-housekeeping off main 7a13599d. PR for CI. Not merged/released — awaiting owner. AI: Claude. Issues disabled → temporary task ID.
