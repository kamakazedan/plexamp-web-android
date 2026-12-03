# Changelog

What changed in each version of plexamp-web for Android, newest first. The
version you're running is in **Settings** (long-press the app's icon).

## 0.3.4 - 2026-12-03

### Fixed

- **"Can't reach" your server, and "Couldn't reach plex.tv", when it was your
  phone stopping this app connecting** while other apps got through (the
  phone's own data switches for the app, or a block that only a restart or
  reinstall clears): the app now says the phone is blocking it, with a
  button to its settings. It finds out only as something fails, by asking
  plex.tv and your player whether the app's requests reach them, and the
  notice goes by itself once they do. A connection that's stopped working
  for every app, in a tunnel say, isn't taken for the phone.
- **Signing in said it couldn't reach plex.tv when plex.tv had answered** with
  an error: it now says plex.tv's error, and to try again in a few minutes.
- Smaller things: where the phone takes away the app's permission to use the
  network, entering your player's address says the phone's blocking the app,
  rather than closing the app.

## 0.3.3 - 2026-12-02

### Fixed

- **Downloads deleted when your server answered wrongly for a while**: a
  playlist the server said was gone, or had lost most of its tracks (as a
  server can while it scans your library or updates, say), was deleted from
  the phone with its tracks at the next check. Now it stays as it is till the
  server says so again an hour or more later. A playlist whose tracks didn't
  all come from the server stays as it was, and a track the server describes
  without its file for a while stays on the phone.
- **Every download deleted if the app couldn't read its list of them**: the
  app now keeps the list before the last one too, and reads that where the
  last one can't be read. Where neither can, it deletes nothing.
- **A track downloaded again could go missing**, were the app stopped just as
  the new file replaced the old one.
- **A download cut short could be kept as the whole track** where your server
  didn't say how big the file is: it's checked against the size the playlist
  gives. An empty file isn't kept either.
- **The app could close, stopping the music**, if something unforeseen went
  wrong as the player asked for one of its files.
- Smaller things: a file the player hasn't got is no longer asked for at every
  update; a saved file (a Missing tracks CSV, say) is offered to the save
  dialog as plain `text/csv`, which some places to save to need; a download the
  page didn't make itself no longer opens your browser without a tap; and the
  page can't load `content://` addresses.

## 0.3.2 - 2026-12-02

### Fixed

- **Downloaded tracks stopped a few seconds in, and were deleted**: when the
  player asked for the rest of a downloaded track part-way through (as the
  next track, loaded ahead while the one before played, starts, say), the
  app answered with the wrong part of the file, so the track stopped after
  its first few seconds. The player then reported the download as broken,
  and the app deleted it on the spot, so offline nothing played till you
  pressed Next. The app now answers with the right part, and never deletes
  a download because it didn't play: it checks the file, downloads it
  again only where it isn't as it was downloaded (keeping the one it has
  till the new one's in), and leaves it alone otherwise. plexamp-web 0.41.4
  also tries the phone again, and skips on rather than waiting in silence.
- **Downloads used mobile data**: with **Play downloads** on **Always**, a
  downloaded track could still come from your server over mobile data,
  played just as the app opened, before the player had heard what's on the
  phone. The app now answers the player's own requests for a downloaded
  track's file from the phone instead, so none of it comes over the network
  (with **Play downloads** on **Always**, or **On mobile data** while you're
  on it). plexamp-web 0.41.4 fixes it in the player too.

## 0.3.1 - 2026-11-27

### Fixed

- **Bluetooth stutters away from Wi-Fi**: while music played, the app asked
  Android to keep Wi-Fi awake even with no Wi-Fi around (in a car on mobile
  data, say), which can keep it looking for the networks it knows. On many
  phones Wi-Fi shares a radio with Bluetooth, whose audio can stutter while
  it looks. Wi-Fi's kept awake now only while the phone's on Wi-Fi.

## 0.3.0 - 2026-11-27

### Changed

- **Switching servers keeps your downloads**: each server's are kept apart,
  and switching to another server no longer deletes the ones you had. They
  stay on the phone, marked with the server they're from, and play from it
  wherever you are (with plexamp-web 0.41.1 or later); they're kept up to date
  again once you're back on that server. Downloads from before this version
  are kept as their server's. Signing out, switching user, or someone else
  signing in still removes them.
- **The lock screen shows a download's cover from the phone** where the
  player gives it from there (another server's downloads), rather than asking
  the network for it.
- **Downloads go gently while music plays**: at most a megabyte a second
  (faster than any music plays), so they don't crowd the phone's Wi-Fi, which
  Bluetooth shares on many phones, or its storage. Full speed otherwise.

### Fixed

- **"Downloading…" on mobile data, with Wi-Fi only**: a download cut off by
  leaving Wi-Fi now says it's waiting for Wi-Fi straight away, and stops
  there, instead of saying it's still downloading.

## 0.2.4 - 2026-11-19

### Added

- **Check for updates** in the player's Settings › About (with plexamp-web
  0.40.4 or later), beside the app's version: it checks your player for a new
  version and opens it straight away (or offers **Reload** while music's
  playing), and checks GitHub for a newer version of the app, to download from
  there. GitHub's asked only when you tap it.

### Changed

- **Downloads show each playlist's own progress**: Settings › Downloads says
  which playlist is being checked for changes or downloaded, with how far that
  one's got ("Downloading… 29 of 88 tracks"), not one count for every playlist
  together. The notification names the playlist too.

## 0.2.3 - 2026-11-19

### Added

- **Check now**: tap **Up to date** in Settings › Downloads to check your
  playlists for changes straight away, on the network you allow, or tap the
  message that your server couldn't be reached to try it again now (it needs
  plexamp-web 0.40.2 or later).

### Changed

- **Download progress counts as each playlist does**: Settings › Downloads and
  the notification count every track on the phone ("76 of 78 tracks"), not only
  those downloaded this time ("1 of 3"), so the numbers agree.
- **A playlist's size includes its covers**, as what downloads use does, so the
  two agree.

## 0.2.2 - 2026-11-19

### Fixed

- **A new version of the player shows up without closing the app.** The player
  on screen kept the version it opened with till the app was closed completely
  (Back only hides it, and it keeps running while music plays), so a new version
  saved meanwhile waited unseen. Now the player moves to it as you open the app,
  or as soon as it's saved if you haven't touched anything since. With music
  playing, **Reload** is offered instead, so the music isn't cut off, and the
  next time you open the app without music playing it moves by itself. The
  player brings its queue back, paused where it was.
- **Settings say why a check for a new version failed**: no answer, refused
  (with the code your player, or something in front of it, answered), something
  else answered (a sign-in page put in front of the player, say), and so on.

## 0.2.1 - 2026-11-19

### Changed

- **The app's icon is in Plex's colours**: gold on charcoal, in the same shape
  as before. Its Settings shortcut too.

## 0.2.0 - 2026-11-18

### Added

- **Downloads**: playlists kept on the phone, to play with no connection or
  without using mobile data. **Download** on a playlist's page in the player
  (it needs plexamp-web 0.40.0 or later), or **Settings › Downloads** there,
  with:
  - **Download quality**: Original (your files as they are, to begin with),
    or High, Normal or Data saver (320, 192 or 128 kbps), converted by your
    server.
  - **Download on**: Wi-Fi only (to begin with), or mobile data too.
  - **Play downloads**: Always (to begin with), On mobile data, or Only
    offline. With your server out of reach they play whatever it says.
  - The phone's free space, what downloads use, and each playlist's size. A
    playlist that won't fit is refused, saying how much it needs.
- **Kept up to date** with your server, on the network you allow, every few
  hours and as the player opens, even with the app closed: tracks added to a
  playlist are downloaded, those taken off removed, and a file changed on the
  server downloaded again. A notification shows how it's getting on, and opens
  Settings › Downloads. (The app asks once to show notifications, as the first
  download starts.)
- **Offline**, the player's Playlists show those on the phone, with their
  covers, and play them.
- **Signing out** in the player, switching user, or **Use another player**
  removes downloads, and the sign-in the app kept them up to date with.

## 0.1.0 - 2026-11-18

The first version.

### Added

- **Setting up**: the app asks for your player's address, and checks it's a
  plexamp-web player (following it where it's moved, to https:// say, but never
  from https:// to http://). Where it ends up on another server, or where it
  would send your sign-in over the internet unencrypted, it asks first.
- **Sign in with Plex** on plex.tv, in your phone's browser, so signing in with
  Google, Apple or a password manager works. The sign-in is handed to the
  player, which then asks for your server and library, as it does in a browser.
  **Other ways to sign in** opens the player's own sign-in page, for its
  offline password or a server's token.
- **The player is saved on the phone**, every file of it, and opens from there:
  with no connection, on mobile data without using it for the player, and when
  your player itself can't be reached.
- **New versions on Wi-Fi**: the app checks when it opens, when the phone joins
  Wi-Fi, and every few hours in the background. Only what's changed is
  downloaded, a new version is put in place whole or not at all, and it's used
  the next time the player opens (or straight away, with **Reload**). A file
  the player can do without (hls.js, an icon) that doesn't come because the
  connection dropped is kept as it was.
- **Playing on** with the screen off or in another app, with what's playing on
  the lock screen and in a notification, and controls for headsets, watches and
  cars. Music pauses when headphones are unplugged or a Bluetooth headset or car
  disconnects.
- **Saving playlist files** asks where to save them, and **Share** (Missing
  tracks) opens Android's share sheet.
- **Signing out** in the player brings back the app's sign-in, and forgets the
  artwork the phone kept.
- **Settings** (long-press the app's icon): your player, the saved copy's
  version, checking for an update now, and **Use another player**, which signs
  you out and forgets everything.
