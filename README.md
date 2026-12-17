# f20pro_mp

A music player built for the **Surfans F20 Pro**: a round 320×320 screen, a scroll
wheel and a handful of physical buttons. Nothing requires the touchscreen — the
wheel and the keys drive the whole UI. Kotlin + Jetpack Compose, with a
bit-perfect audio path to the player's dual ES9018K2M DACs.

## Wheel and buttons

- **Wheel** scrolls the library lists and switches between player and library.
- **Wheel click** opens the selected song, artist, genre or playlist, and plays/pauses.
- **Next / previous** cycle the library tabs (Songs → Artists → Genres → Playlists);
  on the player they skip tracks, and holding them fast-forwards or rewinds.
- **Previous** also acts as back: closes settings and steps to the previous tab.
- **Volume wheel** raises the volume donut over the album art.
- **Hold** on the player opens the controls overlay (shuffle, repeat, settings).
- Optional **iPod-style wheel acceleration**: consecutive clicks in the same
  direction speed the list up, with adjustable trigger and top speed.

## Features

- **Bit-perfect audio**: WAV PCM is streamed straight from the file to a DIRECT
  output thread (no DSP in the path); FLAC, MP3 and ALAC are decoded at their
  native sample rate and bit depth.
- **Library**: songs, artists with collaboration grouping ("A feat. B" folds
  under "A"), genres and playlists; folders can be added or excluded, and the
  library rescans on demand.
- **Player**: full-bleed embedded album art at native resolution, battery ring,
  volume overlay, shuffle and repeat remembered across restarts.
- **Looks**: dark/light/auto themes, seven accent colors plus a dynamic one taken
  from the artwork, and Spanish/English UI.
- **Launcher**: registers as HOME, so the device boots straight into the player.

## Screenshots

Captured on the Surfans F20 Pro.

### Player

| Full-bleed embedded artwork | Hold-menu overlay |
| --- | --- |
| ![Player](screenshots/player.png) | ![Player controls](screenshots/player_controls.png) |

| Volume overlay | Light theme |
| --- | --- |
| ![Volume overlay](screenshots/volume_overlay.png) | ![Light theme](screenshots/library_light.png) |

### Library

| Songs | Artists |
| --- | --- |
| ![Songs](screenshots/library_songs.png) | ![Artists](screenshots/library_artists.png) |

| Genres | Playlists |
| --- | --- |
| ![Genres](screenshots/library_genres.png) | ![Playlists](screenshots/library_playlists.png) |

| Playlist detail |
| --- |
| ![Playlist](screenshots/playlist_detail.png) |

### Settings

| Settings | Appearance |
| --- | --- |
| ![Settings](screenshots/settings_top.png) | ![Appearance](screenshots/settings_appearance.png) |

| Theme | Accent colors |
| --- | --- |
| ![Theme](screenshots/settings_theme.png) | ![Accents](screenshots/settings_accents.png) |

| Artist grouping | Storage |
| --- | --- |
| ![Artists](screenshots/settings_artists.png) | ![Storage](screenshots/settings_storage.png) |

## Install

Grab a ready-to-install APK from the [Releases](releases) section of this repo
on GitHub, or build it yourself:

```bash
cd player
./gradlew assembleDebug        # or ./install.sh to install on a connected F20 Pro
```