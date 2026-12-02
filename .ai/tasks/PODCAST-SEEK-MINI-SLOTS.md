# PODCAST-SEEK-MINI-SLOTS

Owner: Claude · Status: released 0.9.2.125 (PR #49) · Issues disabled → temporary ID

Make the podcast dedicated seek (rewind/forward) buttons show on the compact players — Android Auto mini player and the notification compact view — the way audiobooks already do. Before: podcasts showed track previous/next there and seek only in the full player.

Cause: a podcast episode plays in a queue, so previous/next are available and held the compact SLOT_BACK/SLOT_FORWARD slots; the seek buttons listed SLOT_OVERFLOW as a fallback, so Media3 kept prev/next in the slots and moved seek to overflow. Audiobooks are a single item (no prev/next), so their seek/skip buttons already occupied those slots.

Fix: in MusicService.updateNotification, the podcast seek buttons now claim SLOT_BACK / SLOT_FORWARD with NO overflow fallback (matching the audiobook skip buttons), overriding prev/next on compact. The overflow fallback (SLOT_BACK/FORWARD + SLOT_OVERFLOW) is kept only when the legacy "repurpose next/previous" skip buttons are enabled, since those then occupy the back/forward slots.

Follow-up to PODCAST-AUTO-SEEK-MINI (0.9.2.123), which added the slots but with the overflow fallback that defeated it for podcasts. One file: playback/MusicService.kt. No schema/version/string change.
