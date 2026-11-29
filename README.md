# Aperture

**A calm, private home screen for Android TV.** Aperture replaces your TV's home screen with a clean, cinematic
one: big artwork, what you're watching, your apps, and nothing else. No ads, no "recommended for you",
no tracking.

![Aperture](source/app/src/main/res/drawable-nodpi/banner.png)

![Home](screenshots/01-home.png)

| ![Aperture menu](screenshots/02-aperture-menu.png) | ![Aperture menu, continued](screenshots/03-aperture-menu-continued.png) |
|---|---|
| ![Play Shows with](screenshots/04-play-shows-with.png) | ![Aperture Ambient](screenshots/05-aperture-ambient.png) |

![Recent Apps](screenshots/06-recent-apps.png)

More in [`screenshots/`](screenshots).

## Install

There are two ways to install Aperture. Pick one.

| | **Option 1: let an AI agent do it** | **Option 2: install the APK yourself** |
|---|---|---|
| What it does | Builds Aperture from source with your own keys, installs it, grants its permissions and enables Home | Installs the ready-made APK; you run the permission commands and enter your TMDB key |
| You need | A computer with JDK 17 and the Android SDK tools, an AI coding agent, and a free TMDB key | A computer with ADB, and a free TMDB key |
| Best for | Hands-off setup, plus an undo script for your TV | The quickest install, with nothing to build |

You need a free **TMDB API key** either way. It gives Aperture its artwork and title logos. Get one at
[themoviedb.org](https://www.themoviedb.org) under **Settings → API**.

### Option 1: let an AI agent do it

Give this repo to an AI coding agent, for example [Claude Code](https://claude.com/claude-code), and ask:

> Follow `AGENT_INSTALL.md` to install Aperture on my TV.

The agent follows **[`AGENT_INSTALL.md`](AGENT_INSTALL.md)**. It checks your TV and computer, asks for your
TMDB key, saves your TV's current settings, writes an undo script, builds Aperture with your key, installs it, grants the
permissions it needs and enables the Home button helper. It tells you what each step does and asks before it changes
anything on the TV. You don't need the manual commands below.

### Option 2: install the APK yourself

1. **Download** [Aperture.apk](https://github.com/dallasdondarrion/Aperture/raw/refs/heads/customized/downloads/Aperture.apk).
   It contains no personal TMDB key.
2. **Connect your computer to the TV over ADB.** See [Setup over ADB](#setup-over-adb) below for how to enable
   debugging and connect, on Google TV or Fire TV.
3. **Install it**, from the folder with the file:
   ```bash
   adb install -r Aperture.apk
   ```
4. **Grant the permissions** by running the commands in [Setup over ADB](#setup-over-adb), then open Aperture once so it can
   turn on its Home button helper. On a TCL TV, also run the TCL command there.
5. **Add your TMDB key.** In Aperture, open **Appearance & Artwork → TMDB API Key**, enter your key with the
   remote and choose **Save**.
6. **Pick your player and tracker** in the Aperture menu: **Play Shows with**, and **Connect** for Trakt, Simkl,
   MDBList or WeTrakr.

To update later, install a newer APK the same way (step 3). See [Updating](#updating).

## Setup over ADB

This section is for Option 2 (and a useful reference for Option 1). After installing Aperture, enable debugging in the TV’s **Developer options** and connect your computer. On TVs with **Wireless debugging**, follow the [Android wireless pairing steps](https://developer.android.com/tools/adb#wireless). On Android-based Fire TV devices, enable **ADB Debugging**, run `adb connect TV_IP:5555` with the Fire TV’s IP address, and accept the prompt on the TV.

Run `adb devices -l` to confirm the TV is connected. If several devices appear, use `adb -s SERIAL shell` in place of `adb shell` below, using the TV’s serial from that list.

Run the commands for the features you want. These grants normally persist when you update the same app with `adb install -r`.

```bash
# Let Aperture enable its Home helper, switch Private DNS, and select its screensaver
adb shell pm grant dev.aperture.launcher android.permission.WRITE_SECURE_SETTINGS

# Let Aperture change the screensaver timeout
adb shell appops set dev.aperture.launcher WRITE_SETTINGS allow

# Let Continue Watching read a player's Watch Next entries
adb shell pm grant dev.aperture.launcher android.permission.READ_TV_LISTINGS

# Enable Now Playing in the top bar and Ambient
adb shell cmd notification allow_listener dev.aperture.launcher/dev.aperture.launcher.MediaListener

# Select Aperture as Home on devices that support changing the default launcher
adb shell cmd package set-home-activity dev.aperture.launcher/dev.aperture.launcher.MainActivity
```

Open Aperture once after granting secure-settings access so it can enable its Home-button helper. Your TV’s original launcher stays installed as a fallback. To use the screensaver, open **Appearance & Artwork → Aperture Ambient → TV Screensaver** and select the timeout there. Where the TV provider supplies `READ_EPG_DATA` as an install-time permission, Android grants it automatically.

### TCL TVs only

If the Home helper works until you restart the TV and your TCL firmware supports the `AUTO_START` app operation, allow the helper to start at boot:

```bash
adb shell appops set dev.aperture.launcher AUTO_START allow
```

Then go to **Settings → Accessibility** and toggle **Aperture home button** off and on once. If ADB reports an unknown operation, skip this firmware-specific step.

### Check your setup

```bash
# Default Home activity: look for dev.aperture.launcher
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME

# Running Home helper: look for HomeButtonService under Bound services
adb shell dumpsys accessibility | grep -A 5 -i "bound services"

# Watch Next permissions: look for granted=true
adb shell dumpsys package dev.aperture.launcher | grep -E "READ_TV_LISTINGS|READ_EPG_DATA"
```

## What you get

- **Home**: full-screen artwork of the show or film you're on, with its title logo and a slow pan and zoom.
  The accent colour follows the artwork. Rows for **Continue watching** and your **apps** (pin and reorder them).
  Continue Watching comes from the player you pick: **Nuvio Legacy** uses your **Trakt**, **Simkl**, **MDBList**
  or **WeTrakr** account; **Nuvio + IPTV** uses its own Android TV Continue Watching entries; **Nuvio** and
  **Nuvio Arc** use their own entries and also add not-yet-started next-up episodes from your connected tracker.
  Opening an item starts it in that player. Clock and weather at the top.
- **Privacy pill**: one switch for system-wide ad and tracker blocking via encrypted DNS (NextDNS if you
  have it, otherwise AdGuard DNS), with "pause for 15 minutes / 1 hour" for sites that break. With NextDNS
  it also shows how many trackers it blocked.
- **Recent Apps and Button Mapping**: map any remote button to a Recent Apps popup or straight to an app.
  Recent Apps lists installed apps you opened (system apps like Settings are hidden). Press **Down** on an app
  to close it: this ends its background processes and removes it from the list.
- **TV screensaver**: Aperture Ambient can be the TV's own screensaver, with a start time of 5, 10 or 15 minutes.
- **Aperture Ambient** (screensaver): a slow slideshow of artwork. While music plays (Spotify etc.) it shows
  the album art with **synced lyrics** (word by word when available), or a full-screen **music visualizer**
  that picks out the kick, snare, hi-hats and vocals, locks onto the tempo and pulses on the beat.
- **Themes**, colours taken from the artwork, glassy cards that catch the light, soft UI sounds, seasonal
  touches (snow in December) and a wake-up intro when the TV turns on.
- **Made for weak TV hardware**: everything heavy is pre-rendered, and it was profiled on a real device.

## Requirements

- An Android TV or Google TV, **Android 9 or newer**, controllable over ADB (developer options).
- A computer (Windows, macOS or Linux). To build from source (Option 1), it also needs JDK 17 and the Android SDK
  command-line tools. Gradle comes with the repo (`source/gradlew`). Option 2 needs only ADB.
- **Your own free API keys** (the repo contains none, apart from the shared tracker apps below):

| Key | Needed for | Where |
|---|---|---|
| TMDB API key | Artwork and title logos (**required**) | themoviedb.org → Settings → API |
| Trakt / Simkl / MDBList / WeTrakr client ID | Not needed: shared apps are built in (Simkl is Aperture's own; Trakt, MDBList and WeTrakr come from the original Veil project by trbrnt). Optional, to use your own | trakt.tv/oauth/applications, simkl.com/settings/developer, mdblist.com/developer, wetrakr.com/profile/settings/api |
| NextDNS profile + API key | NextDNS blocking and the blocked counter (optional) | my.nextdns.io |

Keys go in `source/keys.properties` (copy `keys.properties.example`), which git ignores. Continue
Watching works out of the box through the shared tracker apps (`source/trakt.properties`,
`simkl.properties`, `mdblist.properties` and `wetrakr.properties`, public on purpose: TV sign-in apps have no secret). Your
*account* is never put into the app: on the **Connect** screen you pick Trakt, Simkl, MDBList or WeTrakr and sign in
on your phone by scanning a QR code (or typing a short code), like any TV app. One tracker is connected at a
time. To use your own Trakt app instead, pick **Use your own Trakt app** on the Connect Trakt screen and
enter its Client ID with the remote, or set `TRAKT_CLIENT_ID` in `keys.properties` (likewise
`SIMKL_CLIENT_ID` / `MDBLIST_CLIENT_ID` / `WETRAKR_CLIENT_ID`).

Which app opens your shows is chosen once in the Aperture menu (**Play Shows with**: Nuvio + IPTV, Nuvio Legacy,
Nuvio or Nuvio Arc). Nuvio + IPTV, Nuvio and Nuvio Arc need the `READ_TV_LISTINGS` permission from
[Setup over ADB](#setup-over-adb) so Continue Watching can read what those apps publish.

## Permissions, and why

See [Setup over ADB](#setup-over-adb) for the commands and the [install guide](AGENT_INSTALL.md) for additional permissions.

| Permission | What it's used for | What it does **not** do |
|---|---|---|
| Home screen + Home-button helper (accessibility service) | Makes the remote's Home button open Aperture | Sees only the Home key and which app is in front. It can't read the screen or other keys |
| Notification access | Reads "now playing" (song, artist, cover) from media apps | Ignores the contents of your notifications |
| Audio (RECORD_AUDIO) | The visualizer reads the TV's **output** loudness live | No microphone. Nothing is recorded, stored or sent |
| Secure settings (WRITE_SECURE_SETTINGS) | Switches Private DNS, keeps the Home helper enabled, and selects Aperture Ambient as the screensaver | Nothing else |
| TV listings (READ_TV_LISTINGS) | Reads the Continue Watching entries your Nuvio apps publish to Android TV | Reads only the selected player's entries |
| Modify system settings (WRITE_SETTINGS) | Sets the TV screensaver timeout | Nothing else |
| Kill background processes (KILL_BACKGROUND_PROCESSES) | Closes an app when you press Down on it in Recent Apps | Can't force-stop apps or touch anything else |
| Internet | The services below | - |

## Privacy

- **No accounts, analytics, ads or Aperture servers.** Aperture talks directly to these services over HTTPS:
  - **TMDB**: titles of what you're watching, to get artwork.
  - **Trakt, Simkl, MDBList or WeTrakr** (only the one you connect): reads your watch progress with your own login
    and, only when you ask, marks items watched or removes them from Continue Watching (clears paused
    progress; for shows, Trakt hides it from progress, Simkl moves it to "On hold", MDBList marks it
    dropped, WeTrakr puts it on hold, all undoable on the service). Aperture checks the service's "last activity" at
    most once a minute and only fetches the part that changed (plus a refresh every few hours for new
    airings), as the services' sync guides ask.
  - **Open-Meteo**: your chosen city, for the weather.
  - **LRCLIB**: the song currently playing (title, artist, album, length), to get lyrics.
  - **NextDNS API**: your blocked-tracker stats, if set up.
- **Your tracker login** stays on the TV, in Aperture's private storage (excluded from Android backups).
  Switching to another tracker signs Aperture out of the old one.
- **DNS blocking is off until you turn it on.** It uses Android's built-in Private DNS, so it covers every
  app on the TV, and it can be paused or switched off at any time.

## Updating

Aperture doesn't check for updates. To update, install a newer APK over the existing app (`adb install -r Aperture.apk`),
either the one in `downloads/` or one you build yourself. Your settings, permissions and sign-ins stay as they are.

## Undo

The install guide has the agent save your TV's current settings and write an **undo script** for your TV
first. Running it brings back your original home screen, screensaver, DNS and permissions. Aperture itself can
then be removed with `adb uninstall dev.aperture.launcher`. Nothing on the TV's system is removed or modified.

## Building

```sh
cd source
cp keys.properties.example keys.properties   # then fill in your keys
./gradlew assembleRelease                    # → app/build/outputs/apk/release/app-release.apk
```
See [`AGENT_INSTALL.md`](AGENT_INSTALL.md) for installing, permissions and performance notes.

To build the downloadable APK instead (no personal TMDB key), run `./gradlew -PapertureShareable assembleRelease` from the
`source` directory. This skips your local `keys.properties`.

## Credits

Aperture is a fork of [Veil by trbrnt](https://github.com/trbrnt/Veil).

- Built with [Claude Code](https://claude.com/claude-code). Kotlin + Jetpack Compose for TV.
- Artwork and logos from [TMDB](https://www.themoviedb.org). *This product uses the TMDB API but is not
  endorsed or certified by TMDB.*
- Watch progress from [Trakt](https://trakt.tv), [Simkl](https://simkl.com), [MDBList](https://mdblist.com) or [WeTrakr](https://wetrakr.com).
  *Aperture uses Trakt but is not endorsed or certified by Trakt.* The four services' app icons are shown on
  the Connect screen only to identify them.
- Lyrics from [LRCLIB](https://lrclib.net), weather from [Open-Meteo](https://open-meteo.com) (CC BY 4.0).
- [Manrope](https://github.com/sharanda/manrope) font, under the SIL Open Font License 1.1
  ([`licenses/OFL-Manrope.txt`](licenses/OFL-Manrope.txt)).
- NextDNS, Trakt, Simkl, MDBList, WeTrakr, TMDB, Spotify and Nuvio are trademarks of their owners. Aperture isn't affiliated with any of them.

## License

[GPL-3.0](LICENSE). You're free to use, change and share Aperture. If you share a modified version, it has to
be open source under the same license.
