# DOWNLOAD-QUEUE-CANCEL-ALL

Owner: Claude · Status: released 0.9.2.124 (PR #45) · Issues disabled → temporary ID

Add a **Cancel all** action to the Individual songs section of the Manage download queue screen.

- Right-aligned "Cancel all" text button in the song-queue header (shows whenever the queue has items, with or without playlist sections above).
- Confirmation dialog ("Cancel all N queued songs? Downloaded songs are not affected.").
- On confirm, cancels every item in the queue (downloading/queued/restarting/paused) via existing DownloadUtil.cancelDownload. Downloaded songs untouched.

Files: ui/screens/settings/DownloadQueueScreen.kt (new SongQueueHeader); metrolist_strings.xml (cancel_all, cancel_all_downloads_confirm). No schema/version change.
