# Chofo 0.1.6

## New

- **Play starts the best stream by itself.** Chofo tests the direct links and opens the fastest, or a torrent when there is none. If a stream doesn't start, it tries the next one. While it looks, the title's logo fills up with color. To pick a stream yourself, use the sources button next to Play, or turn off **Autoplay** in Settings. Testing downloads up to 2 MB from each link.
- **Download direct links.** They are saved like torrents, with progress, pause and resume, and play offline. Live and copy-protected streams can't be downloaded.
- **A Download button** on each title's page and next to each episode. It lists the sources you can download from. The stream list is now only for playing.
- **File sizes on direct links.** Links that come without a size show the one their server gives. A size with "~" is an estimate.
- **Subtitles from plugins.** The subtitles that come with a link are now first in the player's menu, turn on by themselves in your language, and can be saved with a download.
- **Preferred quality and subtitle language** in Settings. Streams in your language are listed and played first. Qualities your screen can't show are left out.
- **Language labels on torrents.**
- **Cloudflare checks.** When a plugin's site asks whether you're human, Chofo first tries in the background. If it needs you, an **Unlock** button appears. When the app opens, it also checks your plugins and tells you which ones need you.
- **Linux AppImage.** One file with the video player included.
- **Crash reports.** Chofo now sends anonymous reports about crashes, errors and speed. They never include what you watch or search for. You can turn them off in Settings → Crash reports.

## Fixes

- On Linux, fixed a crash that closed the app when a torrent had been used before some screens were drawn.
- **Download Update** in Settings now gets the right file for your device. On Windows and Linux it used to open the Android one.

## Good to know

- Direct links expire. If a download stops because of that, pick the same stream again and it carries on where it was.
- The Linux AppImage needs a recent system (glibc 2.39 or newer, such as Ubuntu 24.04).
