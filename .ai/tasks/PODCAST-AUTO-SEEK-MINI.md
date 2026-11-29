# PODCAST-AUTO-SEEK-MINI

## Implementation — PODCAST-AUTO-SEEK-MINI, Claude, 2026-11-30

Owner asked that the Android Auto mini (compact) player show the podcast seek buttons instead of the track skip buttons. The compact surfaces (Auto mini player, notification compact view) render the SLOT_BACK/SLOT_FORWARD command buttons; the dedicated podcast seek buttons were in SLOT_OVERFLOW (full player only), so the compact card fell back to the default track previous/next.

Fix (one file, MusicService.updateNotification): the dedicated seek buttons now use slots (SLOT_BACK, SLOT_OVERFLOW) and (SLOT_FORWARD, SLOT_OVERFLOW). On the compact surfaces they occupy the back/forward positions (replacing track prev/next for podcast episodes); on the full player they still appear (overflow fallback). The custom-layout order is skipButtons + seekButtons, so if the legacy repurpose-next/previous skip setting (PodcastSkip.EnabledKey) is on, those take SLOT_BACK/FORWARD first and the dedicated seek falls to overflow — in both cases the compact controls seek within the episode, never change track. Music/other content unaffected (seekButtons only built for podcast episodes via podcastSeekButtonAmounts()).

Trade-off: because the compact card has only two slots next to play/pause, track previous/next is replaced by seek there for podcasts (on Auto mini + notification compact, and the full player's primary row; overflow still holds like/etc.). Matches the owner's request. No strings/schema/version/dependency change.

Validation: no local Android SDK in Claude's workspace; relying on PR CI (build/lint/tests). Physical check: Android Auto mini player shows rewind/forward for a podcast episode; tapping seeks within the episode.

Branch podcast-auto-seek-mini off main 7a13599d. PR for CI. Not merged/released — awaiting owner. AI: Claude. Issues disabled → temporary task ID.

## Released — 0.9.2.123 (combined with DOWNLOAD-LOCAL-HOUSEKEEPING), Claude, 2026-11-30

Owner authorized "Publish both" / "Build the release" as a single release. PR #42 merged to main as 08ec38bf with [skip ci] (no separate release); then PR #43 (download-local-housekeeping) merged as d28fd7bf after resolving changelog/.ai append conflicts, cutting one release that carries both. Signed release run 46310981225 (run number 123) succeeded, published v0.9.2.123. Verified public APK: com.rickevans86.wavelength, versionCode 280123, signing cert 9056f5a0…46f8 (unchanged). AI: Claude.
