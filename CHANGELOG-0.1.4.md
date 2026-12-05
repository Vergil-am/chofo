# Chofo 0.1.4

## New

- **Android TV and Google TV.** Chofo now runs on TVs and shows up on the TV home screen with its own banner.
  - Everything works with the remote: a clear highlight shows where you are, and going back returns you to the item you were on.
  - Player controls for the remote: ← / → skip 10 seconds, OK plays or pauses, ↑ / ↓ show the controls, and Back closes a panel, then the controls, then the player. Play/pause, rewind and fast-forward keys work too.
  - Margins for TVs that crop the edges of the picture.
  - A warning when a torrent is bigger than the free space on the device, before it stops part way.
  - TVs without Android System WebView get a message instead of a crash on sources that need it.
- **New Episodes and New Anime Episodes.** Two new rows on Home with episodes that aired recently. Select a card to play the episode; long press or right click to open the show.
- **New icon and startup animation.** A new keyhole logo for the app icon, the TV banner and the desktop app. When the app opens, the eye in the keyhole looks around, then the view zooms through the keyhole into the app.
- **Keyboard navigation on desktop.** The arrow keys move between cards, rows and buttons, and Enter opens them. The highlight shows while you use the keyboard and hides when you click.
- **Simpler title page buttons.** The main button now reads **Play** for movies and **Play S2 E3** for shows. The watchlist button is now a round list icon next to the heart, and on phones all three fit on one line.

## Fixes

- Fixed a crash when several direct link providers searched at the same time.
- The startup animation now plays on Google TV.
