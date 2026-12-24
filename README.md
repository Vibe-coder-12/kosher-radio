# Kosher Radio

An Android radio player for news and talk, with a fixed list of stations and podcasts. It plays
sound only: there are no pictures, no video, no links and no browser.

## Download

| | App | Download |
|---|---|---|
| <img src="icon.png" width="56" alt="Dark blue icon with a white radio"> | **Kosher Radio** (Android 7 or newer) | [KosherRadio.apk](https://github.com/Vibe-coder-12/kosher-radio/releases/download/apk-latest/KosherRadio.apk) |

To install, open the download link on the phone and open the file. Android may ask to allow
installing from the browser. A newer version installs over the old one.

## Stations

| Group | Stations |
|---|---|
| BBC | BBC News (live), Radio 4, Radio 4 Extra, Radio 5 Live, World Service, World Service News |
| News and talk | LBC, LBC London, LBC News, GB News, Times Radio, Talk, i24NEWS (English) |
| American news and talk | NPR, WNYC, WTOP, Fox News Radio, Bloomberg Radio, C-SPAN Radio, WABC, WGN, KFI |

Some American stations may not play outside the United States.

## Podcasts

| Group | Podcasts |
|---|---|
| Latest news, a few minutes | NPR News Now and ABC News Update (both every hour), Times Radio News Briefing, Bloomberg News Now |
| BBC | Newscast, Global News Podcast, The Global Story, Six O'Clock News, The World Tonight, Newshour, Best of Today and more |
| American | Up First, The NPR Politics Podcast, The Fox News Rundown, Reuters World News |

## What the app does

- **Keeps playing** with the screen off or while another app is open.
- **Pause and go back:** BBC stations can go back up to 6 hours, to the start of the programme or
  of the hour. Most other stations can go back as far as when you started listening, up to 3
  hours. WGN and i24NEWS can only be paused.
- **Podcasts:** download an episode to hear it without internet, or play it faster, up to twice
  the speed. The app remembers where you stopped.
- **Your own list:** hide stations or change their order, with "Hide or move stations…" at the end
  of the list.
- **Keypad phones:** up/down or 2/8 move, 1/3 change group, OK or 5 plays, 0 pauses, 7/9 go back or
  forward 30 seconds, * goes back to the start, # returns to live, 4/6 change the volume.

Listening uses mobile data. i24NEWS uses the most, up to about 300 MB an hour, so it is best on
Wi-Fi; the app says so each time it is chosen.

## What is in this repository

| File or folder | What it is |
|---|---|
| `app/src/main/java/org/kosherradio/` | The app's code (Java) |
| ↳ `Stations.java`, `Podcasts.java` | The lists of stations and podcasts |
| ↳ `RadioActivity.java` | The screen and the keypad keys |
| ↳ `RadioService.java` | The player, which keeps going in the background |
| ↳ `Schedule.java` | BBC programme names and times |
| ↳ `Recorder.java`, `RecordingDataSource.java` | Going back on stations that keep no past sound |
| ↳ `Downloads.java` | Podcast episodes saved on the phone |
| `app/src/main/res/` | The icons and the app's name |
| `icon.png` | The app's icon, for this page |
| `tools/probe_streams.py` | Checks that every station and podcast address works |
| `build.gradle`, `settings.gradle`, `gradle.properties`, `app/build.gradle`, `.github/workflows/` | How GitHub builds the APK |
| `CLAUDE.md` | Detailed technical notes for working on the code |
| `LICENSE`, `THIRD-PARTY.md`, `THIRD-PARTY-LICENCES.txt` | The licence, and those of the parts made by others |

For Jewish music there is a separate app, [Kosher Music](https://github.com/Vibe-coder-12/kosher-music).

## Copyright

Copyright (C) 2026 Vibe-coder-12. All rights reserved. You may download the finished app and run it for personal use. You may not copy,
change, share or sell the code or the app without written permission. The full terms are in
[LICENSE](LICENSE). Libraries and fonts keep their own licences: see [THIRD-PARTY.md](THIRD-PARTY.md).

## Caution

The copyright holder has not had this program legally checked, and does not know whether any
part of it, or the radio streams and podcasts it plays, and its recording of a stream on the
phone for rewinding, infringes anyone's copyright or other rights. No promise is made that
it does not. Whoever downloads or uses it does so at their own risk.

If you believe that something here infringes your rights, please open an issue on this
repository so that it can be looked at and, if needed, removed.
