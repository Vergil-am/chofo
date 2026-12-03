# Changelog

## 0.1.2 — 2026-11-28

### New

- **Accounts and watch sync (optional).** On first launch you can sign in, sign up, or keep using the app locally. Settings has a new Account section where you can see the sync status, sync now or sign out. Watch progress syncs across your devices, and the newest change wins. When you're signed out, nothing leaves the device.
- **Google sign-in.** Use "Continue with Google" on Android (account picker) and on desktop (signs in through the browser).
- **Stremio add-ons.** Install any stream add-on by pasting its manifest URL (`https://` or `stremio://`). You can reorder, configure and remove add-ons, or restore the built-ins. The four built-in providers are now preinstalled add-ons.
- **Watchlist.** Give a title a status (Watching, Plan to watch, On hold, Completed, Dropped) from its page. The watchlist has its own row on Home and syncs with your account.
- **Library tab.** Replaces Downloads. Downloads are grouped by movie or show (by season and episode), and your favorites and watchlist live here too.
- **Smarter Continue Watching.**
  - It reopens the exact stream you were watching.
  - Once an episode is 90% watched, its card moves on to the next episode, playing from the same source.
  - Finished movies and shows you've caught up on leave the row and are marked Completed.
  - Each card has a menu (⋮, long press or right click) to open the details, start from the beginning or remove it.
- **Show play button follows your history.** It reads "Continue S2E3", "Watch S2E4" or "Rewatch S1E1" and plays straight away.
- **Straight to the stream list.** Watching opens the stream list of the add-on you used last for that title, with "Continue with the same stream" at the top.
- **Player:**
  - An audio track menu for files with several tracks (dual-audio, dubs, commentary).
  - Sources and Episodes panels let you switch streams or episodes without leaving the player.
  - Torrent stats (peers, speed, progress) under the top bar.
- **Buffer before playback (optional).** You can have the app download 10, 25, 50 or 100 MB of a torrent before the player opens (Settings > Playback). "Play now" skips the wait.
- **Downloads resume after a restart.** Unfinished downloads pick up where they left off when the app restarts, without re-checking the files.
- **New look.** Near-black theme with one accent colour. The Home hero has title logos, buttons and cards are glass, and seasons are shown as pill tabs. Desktop and landscape get a full-height navigation rail.

### Fixes

- App updates no longer wipe your favorites, watch history and downloads. The database is now migrated instead of rebuilt.
- Leaving the player now saves your exact position. Before, up to 5 seconds of progress was lost.
- A download is only marked complete once every piece is verified. Before, large files could finish with data missing.
- The subtitle you pick for a download now survives pausing and app restarts.
- Episode files are matched precisely: E1 no longer matches E10 or E12, and names like `Show_S01E05_eng` are found.
- Anime downloads are saved as anime, so their progress joins your streamed history.
- Replaying a torrent right after leaving it no longer breaks playback.
- Backdrops on Home and the details page are sharp on large desktop windows.
- A stalled provider no longer hangs a screen. Network requests now time out.
- Your theme and navigation history are remembered. Android restores where you were after the system closes the app.
- Desktop: leftover temporary files from an interrupted start are cleaned up.

### Under the hood

- Opening downloaded files and the download lists is faster; this no longer blocks the screen or re-runs constantly.
- Every screen's state lives in a ViewModel, and the large screens are split into smaller files.
- Errors that were silently swallowed are now logged.
- There are new tests for database migrations, resume data, episode and video file matching, and subtitle and metadata parsing.
- The app version is defined once, in `gradle.properties`.
- Android release builds can be signed with a real key (see `keystore.properties.example`).
- Android Gradle Plugin 9.5.3.
