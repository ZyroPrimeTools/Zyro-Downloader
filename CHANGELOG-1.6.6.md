# Zyro Downloader v1.6.6

## Unlimited simultaneous downloads + working custom limit

The custom limit was capped at 10 in three separate places, so values above 10 were rejected or silently clamped:

- `Prefs.concurrentLimit()` clamped every stored value to `1..10`.
- The "Custom simultaneous downloads" dialog rejected anything outside `1..10`.
- `DownloadService` used a fixed thread pool of 10, so even a higher limit could never run more than 10 downloads at once.

Fixes:

- `Prefs` now supports `LIMIT_UNLIMITED (-1)` plus numeric custom values from 1 to 100 (`MAX_CUSTOM_LIMIT`). Old stored values above 10 are honoured instead of being clamped.
- Settings > Downloads now has a dedicated **Unlimited** chip next to Custom. When selected, the status line reads "Limit: Unlimited — all queued downloads can run at once."
- The custom dialog accepts `1–100`, or the text `unlimited` (also `no limit`, `none`, `0`, `-1`) to remove the limit completely.
- `DownloadService` uses a cached thread pool that grows on demand, and the slot gate treats unlimited as "always allow". The user's setting is now the only limit — the old hidden 10-thread ceiling is gone.

Version: 1.6.6 (versionCode 18)
