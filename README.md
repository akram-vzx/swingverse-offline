# Swingverse Offline

An Android app that runs the web game https://25d.earthtojake.com/ in a full-screen WebView,
online or completely offline.

## Start screen

- **ONLINE MODE**: checks the site; if there is an update it downloads it automatically, then starts the game.
  Everything that is already on the device is read from it. Only the live parts (leaderboard, play counts,
  live players) go to the real server.
- **OFFLINE MODE**: no connection at all. The game must have been downloaded once.
- **UPDATE GAME**: manual update from the site. The box blinks and a white NEW UPDATE tag appears when the
  app detects that the site has something new.
- **RESET GAME**: deletes the downloaded game files (and, optionally, your in-game progress).

Entering the game, in either mode, turns the phone to landscape. Inside the game, Back opens the pause menu
and two quick Backs leave. To pull down the notification shade in the game, swipe from the top edge once to
reveal the status bar, then swipe again (standard Android behaviour for full-screen apps).

## How it works

- The first download (and every update) reads the home page, follows every file it names, reads the island
  tile index, and asks for the encrypted scene blocks the same way the game does, keeping them decrypted
  on the device. Only missing or changed files are downloaded.
- While playing, every request is answered from the device (`OfflineServer.kt`). `offline-shim.js` is injected
  into the page and answers the game's encrypted scene-block requests locally.

## Look

The start screen is drawn in code (`ComicView.kt`) in a Spider-Verse sunset palette (coral sky with fading
halftone dots, a low sun behind three rows of New York rooftops, salmon boxes whose dots fade in a different
direction each) with the supplied logo (`menu_logo.png`) and a soft glow behind it. Texts and boxes carry a
lavender/pink glitch fringe. Every 3.4 s a short burst tears the logo, one box and a few streaks sideways;
every 1.5 s a smaller, weaker burst does a part of the same. When an update is found, the UPDATE GAME box
glows in the city's glow colours and a white NEW UPDATE tag appears.
`ui.ttf` (`app/src/main/assets/fonts/`) is used for the boxes and the NEW UPDATE tag only; everything
else uses the system font.
The launcher icon (a sun hidden behind the New York skyline, in the game's own colours) is in
`app/src/main/res/drawable-nodpi/`, with a monochrome layer for Android 13 themed icons.

## Performance

The game already scales its own resolution and detail to the device. What the app adds, without touching
the picture: while the game is open the screen is held at 60 Hz (`Cfg.GAME_REFRESH_HZ`, set it to 0 to
disable), so a 90 or 120 Hz screen does not draw frames the game does not need; and WebView safe-browsing
lookups are off, since everything is served locally. The start screen redraws continuously only during a
glitch burst or while the update glow runs.

## Signing key

`swingverse.keystore` (project root) signs every build, so a new APK always installs over the previous one.
**Keep this file and never change it**, otherwise the next update will conflict with the installed app.

## Build

GitHub Actions (`.github/workflows/build.yml`) builds `Swingverse.apk` on every push and attaches it to the
release when a `v*` tag is pushed.

## Changing the game address

One line in `app/src/main/java/com/swingverse/offline/Cfg.kt`.
