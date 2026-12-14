# SamFlix

SamFlix is a custom app built for one thing: the best possible way to watch Sam's
library on your TV. It works on **Android TV / Google TV** (Chromecast with Google TV,
Google TV Streamer, Sony, TCL, Hisense, Philips and most other smart TVs and boxes) and
on **Amazon Fire TV** (Fire TV Stick, Fire TV Cube and Fire TV smart TVs).

<p align="center">
  <a href="docs/media/samflix-preview.mp4"><img src="docs/media/samflix-preview.gif" width="800" alt="SamFlix on a TV: trailers as you browse, 4K with HDR10 and Dolby Vision, every edition, downloads, skipping intros, the Kids tab and OpenDyslexic subtitles"></a>
  <br><sub>▶ Click for the full-quality video</sub>
</p>

### What SamFlix does

- 🎬 **Trailers as you browse.** Rest on a film or show and its trailer starts playing,
  filling the screen behind the details. In *All Movies* and *All TV Shows* a preview
  opens right above the row you're on. Black bars are trimmed automatically.
- ⬇️ **Downloads.** Some 4K films are so big they can't stream smoothly over the
  internet at full quality. SamFlix can download (cache) them to the TV or a USB drive
  first, so you watch them in their best possible quality, with no buffering. Downloads
  also play with no internet at all, and what you watch offline is added to your history
  once you're back online.
- 📶 **Bandwidth optimisation.** SamFlix finds the fastest way to reach the server,
  lowers the quality by itself if your connection struggles and raises it again as soon
  as it recovers, so playback keeps going instead of buffering.
- ✨ **The best picture your TV can do.** Specialised handling of **HDR10 and Dolby
  Vision**, so 4K HDR films look the way they should on your TV (this is one of the
  features the Play Store won't approve). The TV's refresh rate is matched to the film,
  and if your TV can't show a format, SamFlix picks the compatible version automatically.
- 🔊 **Advanced audio.** SamFlix handles advanced audio formats like **Dolby TrueHD,
  Dolby Atmos and DTS / DTS-HD**: sent untouched to your soundbar or receiver when it
  supports them, and switched to a compatible track automatically when it doesn't.
- 🔤 **Subtitles your way.** The **OpenDyslexic** font for easier reading,
  **colour-blindness modes**, your choice of size, colour, position and background, and
  subtitles fetched automatically when the file doesn't have the ones you need.
- 📺 **Made for TV shows.** Skip intro and skip credits, the next episode plays
  automatically, previous/next episode buttons, *Watch from beginning*, and an "Are you
  still watching?" check so the TV can go to sleep.
- 🧸 **A Kids tab** with only the titles picked for kids.
- 🔄 **Always up to date.** SamFlix installs its own updates with one click.

### Why isn't it in the Play Store?

SamFlix is made just for SamFlix, not for an app store. It has a number of features the
Google Play Store won't approve, such as its specialised HDR and Dolby Vision handling
and installing its own updates directly from GitHub, and hosting it on GitHub means it can get new features and fixes the same day
instead of waiting for Google's or Amazon's app store process.

So it's installed with a free app called **Downloader** instead. It takes about 10
minutes and you only do it once: after that, SamFlix keeps itself up to date.

**Pick your TV:**

- [Android TV / Google TV](#android-tv--google-tv)
- [Amazon Fire TV](#amazon-fire-tv)

Then [sign in](#sign-in-to-samflix). If something goes wrong, see
[If something goes wrong](#if-something-goes-wrong).

> **The SamFlix download link (you'll type it into Downloader):**
> ## `samflixapk.mrfantastic.org`

---

## Before you start

You need:

- Your TV remote.
- A phone or computer, to sign in to Plex at the end.
- Your own Plex account (the one Sam shared the library with).

### Using the remote

You only need four buttons:

<img src="docs/install/remote.png" alt="The arrows move around, the middle button selects, Back goes back one screen, Home goes to the home screen" width="640">

### Why "unknown sources"?

TVs only install apps from their own app store unless you say otherwise. To install
SamFlix you give **one app, Downloader**, permission to install apps. That's the switch
called **Unknown sources** or **Install unknown apps**.

- It only applies to the app you turn it on for (Downloader, and later SamFlix itself
  for its updates). Other apps still can't install anything.
- Your TV shows a warning when you turn it on. That's normal: it says the same thing for
  every app that doesn't come from the store.
- You can turn it off again afterwards if you like (SamFlix will ask to turn its own
  switch on once, the first time it updates).

---

## Android TV / Google TV

Menu names can be slightly different from one TV make to another, but they're always
in the same places. The pictures below are from Android TV; on Google TV the screens look
almost the same.

### Step 1: Install Downloader

1. Press **Home**.
2. Open the **Google Play Store** (on Google TV: go to **Apps** at the top of the screen,
   then **Search for apps**).
3. Search for **Downloader**.
4. Choose **Downloader by AFTVnews** (an orange icon with a white arrow) and select
   **Install**.
5. When it's installed, select **Open**, then press **Home** to come back. You'll use it
   in Step 4.

### Step 2: Turn on developer mode

On Google TV, and most newer Android TVs, the **Unknown sources** switch stays locked
until "developer mode" is on. Developer mode only unlocks this setting; it doesn't change
anything else about your TV.

1. Press **Home**, then open **Settings** (the gear icon at the top right; on Google TV,
   select your profile picture first, then **Settings**).
2. Open **System** → **About**.
   *(Older Android TVs: **Device Preferences** → **About**.)*
3. Move down to **Android TV OS build** (at the bottom of the list).
4. Press the **middle (select) button 7 times** in a row.

<img src="docs/install/tv-1-about-build.png" alt="About screen with Android TV OS build highlighted" width="300">

5. A message says **"You are now a developer!"** If it says you're *already* a
   developer, that's fine too.

<img src="docs/install/tv-2-now-a-developer.png" alt="The message 'You are now a developer!'" width="440">

6. Press **Back** until you're at the main **Settings** screen.

### Step 3: Let Downloader install apps (unknown sources)

1. In **Settings**, open **Apps**.

<img src="docs/install/tv-3-settings-apps.png" alt="Settings with Apps highlighted" width="300">

2. Move down and open **Security & restrictions**.

<img src="docs/install/tv-4-apps-security.png" alt="Apps with Security & Restrictions highlighted" width="300">

3. Open **Unknown sources**.

<img src="docs/install/tv-5-unknown-sources.png" alt="Security & Restrictions with Unknown sources highlighted" width="300">

4. You'll see a list of apps, each with a switch. Move to **Downloader** and press the
   middle button so its switch turns **on** and it says **Allowed**.

<img src="docs/install/tv-6-downloader-off.png" alt="Downloader's switch, off: Not allowed" width="300">
<img src="docs/install/tv-7-downloader-on.png" alt="Downloader's switch, on: Allowed" width="300">

5. Press **Home**.

> **Can't find Security & restrictions?** On some Google TVs it's under
> **Settings → Privacy → Security & restrictions**, or **Settings → Apps → Special app
> access → Install unknown apps**. Or skip this step: when Downloader tries to install
> SamFlix in Step 5, the TV shows a message with a **Settings** button. Select it, turn
> **Downloader** on, then press **Back**.

### Step 4: Download SamFlix

1. Open **Downloader** (press **Home**, then find it in your apps).
2. If it asks for permission to access files, choose **Allow**. If it shows a
   "quick start" or "what's new" message, choose **OK**.
3. On the **Home** tab, select the box that says **Enter a URL or Search Term**.
4. Using the on-screen keyboard, type exactly:

   **`samflixapk.mrfantastic.org`**

5. Select **Go**. SamFlix downloads (about a minute).

### Step 5: Install SamFlix

1. A screen asks **"Do you want to install this app?"** Select **Install**.
2. If **Google Play Protect** shows a warning (for example "Unsafe app blocked" or "Send
   app for a security check?"), choose **More details → Install anyway** or **Don't
   send**. Play Protect warns about every app that isn't from the Play Store; it doesn't
   mean anything is wrong with SamFlix.
3. When it says **App installed**, select **Done**.
4. Downloader offers to delete the install file. Select **Delete**, then **Delete**
   again. SamFlix stays installed; this only removes the downloaded file to free up
   space.

### Step 6: Open SamFlix

Press **Home**. SamFlix is in your apps (on Google TV: **Apps** at the top, then
**Your apps**). To keep it on the home screen, highlight it, hold the middle button and
choose **Add to favourites** (or **Move**).

Now [sign in](#sign-in-to-samflix).

---

## Amazon Fire TV

### Step 1: Install Downloader

1. Press **Home**.
2. Go to **Find** (the magnifying glass) → **Search**.
3. Type **Downloader** and choose it from the suggestions.
4. Choose **Downloader** (an orange icon with a white arrow, by AFTVnews) and select
   **Get** or **Download**.
5. When it's installed, press **Home**. You'll use it in Step 4.

### Step 2: Turn on Developer options

Amazon hides the setting for installing apps until **Developer options** is turned on.
Turning it on only reveals that menu; it doesn't change anything else.

1. Press **Home** and open **Settings** (the gear icon at the right of the menu bar).
2. Open **My Fire TV**.
   *(Some newer Fire TVs: **Device & Software**.)*
3. Open **About**.
4. Your Fire TV's name is at the top (for example **Fire TV Stick 4K**). Highlight it
   and press the **middle (select) button 7 times** in a row.
5. A message says **"You are now a developer"**, or **"No need, you are already a
   developer"**. Either is fine.
6. Press **Back** once. **Developer options** now shows under **About**.

### Step 3: Let Downloader install apps (unknown sources)

1. In **My Fire TV**, open **Developer options**.
2. Open **Install unknown apps**.
   *(Older Fire TVs: **Apps from Unknown Sources** → **Turn On**. You can then skip to
   Step 4.)*
3. Highlight **Downloader** and press the middle button so it says **ON**.
4. Press **Home**.

> **Downloader isn't in the list?** Some Fire TVs have a fault where the list is empty
> or misses Downloader. Check for a Fire TV update (**Settings → My Fire TV → About →
> Check for updates**), restart the Fire TV (unplug it for 10 seconds), and try again.
> If it's still missing, let Sam know.

### Step 4: Download SamFlix

1. Open **Downloader** (press **Home**, then **Apps**: the icon with three squares and
   a plus).
2. If it asks for permission to access files, choose **Allow**. If it shows a "quick
   start" or "what's new" message, choose **OK**.
3. On the **Home** tab, select the box that says **Enter a URL or Search Term**.
4. Using the on-screen keyboard, type exactly:

   **`samflixapk.mrfantastic.org`**

5. Select **Go**. SamFlix downloads (about a minute).

### Step 5: Install SamFlix

1. A screen shows SamFlix with an **Install** button. Select **Install**.
2. When it says **App installed**, select **Done** (not *Open*).
3. Downloader offers to delete the install file. Select **Delete**, then **Delete**
   again. SamFlix stays installed; this only removes the downloaded file to free up
   space.

### Step 6: Open SamFlix

Press **Home**, then **Apps** (three squares and a plus). SamFlix is at the end of the
list. To put it on the menu bar, highlight it, press the **menu button (☰)** and choose
**Move to front**.

Now [sign in](#sign-in-to-samflix).

---

## Sign in to SamFlix

The first time you open SamFlix it shows a short code:

<img src="docs/install/samflix-sign-in.png" alt="SamFlix sign-in screen showing a four-letter code" width="560">

1. On your phone or computer, go to **plex.tv/link**.
2. Make sure you're signed in to **your own** Plex account (not someone else's). SamFlix
   uses whichever account enters the code, so your watch history and Continue Watching
   are yours.
3. Type the code from the TV and select **Submit**.

The TV moves on by itself within a few seconds. That's it. Enjoy!

---

## Updates

SamFlix updates itself; there's nothing to download again.

When an update is out, SamFlix tells you when you open it:

<img src="docs/install/samflix-update-offer.png" alt="Update available: Update now, Later, Skip this one" width="480">

Select **Update now**. **The first time only**, SamFlix asks for permission to install its
own updates (the same "unknown sources" permission as Downloader, but for SamFlix):

<img src="docs/install/samflix-update-ready.png" alt="A SamFlix update is ready: Continue or Not now" width="480">

1. Select **Continue**.
2. On the next screen, turn on the switch for **SamFlix** (it changes to **Allowed** /
   **ON**), exactly like you did for Downloader:

<img src="docs/install/tv-7-switch-on.png" alt="SamFlix switch turned on: Allowed" width="300">

3. Press **Back**. The update installs, SamFlix closes for a moment, and you open it
   again.

From then on, updates install with one click.

---

## If something goes wrong

| What you see | What to do |
|---|---|
| Downloader says **"Unknown sources" is disabled**, or the Install button is greyed out | Downloader isn't allowed to install apps yet. Go back to **Step 3** (and on Android TV / Google TV, **Step 2** first). |
| **App not installed** | Usually not enough space. Delete apps you don't use (or old downloads in Downloader's **Files** tab) and try again. |
| **There was a problem parsing the package** | The download was interrupted. In Downloader, type the address again and download it again. |
| Downloader shows a web page or an error instead of downloading | Check the address is exactly `samflixapk.mrfantastic.org` (no spaces, no `www`). |
| The sign-in code has stopped working | Codes run out after a while. Press **Back** and open SamFlix again for a new code. |
| SamFlix says it can't reach the server | Check your TV's internet connection, then try again. If it keeps happening, let Sam know. |
| Anything else | Message Sam, with a photo of the screen if you can. |

To open this page on a phone or computer: **samflixapp.mrfantastic.org**

### Turning the TV off when no one's watching

If nobody answers **"Are you still watching?"** for 5 minutes, SamFlix stops and can put
the TV box to sleep. The TV then turns off too, if HDMI-CEC is on (Fire TV: **Settings →
Display & Sounds → HDMI CEC Device Control**; Google TV: **Settings → Display & Sound →
HDMI-CEC**). Find the switch in SamFlix under **Settings → Turn the TV off if no one answers**:

- **Allow**: select it. SamFlix opens Android's screen for allowing it: either say yes, or
  (on most TV boxes) choose **SamFlix** in the Accessibility list, turn it on and say OK.
  Android warns that this gives SamFlix control of the device; SamFlix only uses it to put
  the box to sleep.
- **Not available**: this TV box doesn't let apps turn it off. SamFlix still stops playing,
  and the box sleeps on its own timer.

---

## For developers

<details>
<summary>Building and releasing</summary>

Native Android TV app: Kotlin, Jetpack Compose, Media3/ExoPlayer, with the FFmpeg audio
decoder.

- **Builds:** every push to `main` builds a signed release APK with GitHub Actions
  (`.github/workflows/build.yml`) and publishes it to
  [SamFlix-releases](https://github.com/SenPalpaMemes/SamFlix-releases/releases/latest)
  as `SamFlix.apk`. The in-app updater checks that repository's latest release.
- **Signing:** the release key comes from the `SIGNING_KEYSTORE_B64` repository secret;
  it is never committed. The key must not change, or installed copies can't update.
- **Tests:** `.github/workflows/emulator.yml` runs the app on Android TV emulators
  (Android 9, as Fire OS 7, and Android 14) against a mock Plex server
  (`tools/mock_plex.py`, driven by `tools/emulator_test.sh`).
- **Install guide screenshots:** `.github/workflows/guide-screenshots.yml` (run by hand)
  captures the Android TV settings screens used above (`tools/guide_shots.sh`).
- **Local build:** `./gradlew assembleRelease` (output in `app/build/outputs/apk/release/`).

| Area | Code |
|---|---|
| Plex API, sign-in, servers, trailers | `app/src/main/java/tv/plexflix/app/data/Plex.kt` |
| Home, rows, library grids, details | `ui/Browse.kt`, `ui/DetailActivity.kt`, `ui/MainActivity.kt` |
| Trailers and artwork | `ui/Backdrop.kt` |
| Playback | `player/PlayerActivity.kt` |
| Updater | `data/Updater.kt`, `ui/Updates.kt` |
| Settings | `ui/Settings.kt` |

</details>
