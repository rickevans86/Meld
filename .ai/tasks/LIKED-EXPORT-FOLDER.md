# LIKED-EXPORT-FOLDER

Owner: Claude · Status: released 0.9.2.124 (PR #46) · Issues disabled → temporary ID

Fix duplicate Liked-songs export folders. Liked downloads used two names depending on entry point: the playlist menu builds "YouTube - <real name>" = "YouTube - Liked Music", while the auto-download worker and auto-playlist screen hard-coded "YouTube - Liked songs" → a second folder for the same songs.

Fix: shared constant PlaylistAutoDownload.LIKED_EXPORT_FOLDER = "YouTube - Liked Music" (owner-chosen name), used by both hard-coded paths so every path writes into the folder the playlist menu uses.

Files: playback/PlaylistAutoDownload.kt (constant + queue call); ui/screens/playlist/AutoPlaylistScreen.kt (download + export actions). Spotify liked ("Spotify - Liked songs") unchanged. Existing duplicate folder stays on disk until deleted. No schema/version change.
