# pearpin

Share your location with friends, straight from phone to phone. No server, no account.

pearpin is a small location sharing app for Android. Two phones become friends by scanning each other's QR code, then each sees the other on a map. Nothing goes through a server: it runs on the [Pear](https://pears.com/) peer-to-peer stack. HyperDHT finds the other phone and opens an end-to-end encrypted Noise connection, and Bare Kit runs the same JavaScript inside the app that the tests run in Node.

It is built the same way as [pearbell](https://github.com/knownasilya/pearbell): a shared JS core in a Bare worklet, a Kotlin foreground service that talks to it over newline-delimited JSON, and a Jetpack Compose UI.

## Using it

1. **Say your name.** Friends see it on their map. Change it later from the ⋮ menu.
2. **Add a friend.** Both of you open **Add a friend**. One scans the other's code (or pastes it). Either direction works, and each code is good for one friend.
3. **See each other.** Friends show on an OpenStreetMap map, with their distance, how fresh the fix is and their battery. Tap a friend to:
   - **Ping** — a nudge: their phone shows "Sam pinged you", with Ping back. If they're offline, it goes out when they come back (within an hour), and the button says *Pinging…* until it arrives.
   - **Refresh** — ask their phone for a fresh reading right now.
   - **Directions** — open the spot in your maps app.
   - **Share my location** — hide from just this friend. They forget your last location at once.
   - **Remove** — on both phones. To share again, add each other again.

**No tracking.** pearpin never follows you around in the background. Opening the app takes one location reading, shares it, and asks each friend's phone for one in return (at most once a minute, however often you open it). A friend's phone takes a reading only when asked, and skips it when its last one is under a minute old. So each person is as fresh as the last time someone opened the app, and the battery is left alone.

**Pause** (top of the map) hides you from everyone at once and keeps your per-friend choices for when you resume.

**A clear notification area.** A ping is the only thing that shows a notification. Android requires one notification while an app runs in the background; pearpin puts it in a minimized channel, so it has no status bar icon and stays folded at the bottom of the shade (expand it to see who can see you, with Pause). Pings, removals and app updates show as banners inside the app while it is open. Android's own location indicator still appears while the phone reads its location.

## How it works

```
 phone A                                                   phone B
 ───────                                                   ───────
 Compose UI ─┐                                       ┌─ Compose UI
 Tracker ────┤ Hub ⇄ PinService ⇄ IPC ⇄ worklet ◀─HyperDHT (Noise)─▶ worklet ⇄ IPC ⇄ PinService ⇄ Hub
             └ (LocationManager)        shared/pearpin.js              shared/pearpin.js
```

- **Every phone listens and one side dials.** Each phone runs a HyperDHT server on its own key and only lets in its friends' keys. Between two friends, the phone with the lower key dials and redials (1 s back-off, up to 30 s, and at once on a network change); the other waits. So there is one connection per pair and no duplicates to sort out.
- **Invites** are the inviter's public key plus a random one-time token. While the Add a friend screen is open, the inviter's firewall lets one stranger in to show the token; after that, each side only accepts the other's key.
- **Location** comes from Android's own `LocationManager` (no Google Play services), one reading at a time: when the app opens, when a friend asks (`locate`), or when you tap the locate button. Readings use balanced accuracy (Wi-Fi and cell, tens of meters), reuse a recent reading another app made when there is one, use GPS only when nothing else is available, and give up after 30 s. Friends' last readings are kept on the phone, so the map isn't empty while they are offline.
- **The foreground service** keeps the worklet and the connections alive. Its notification is minimized (see above).
- **Pings** wait in an outbox until the friend's phone acks them, so one sent to an offline friend arrives when they reconnect (within an hour). A resent ping never notifies twice.

The wire protocol is documented at the top of [shared/protocol.js](shared/protocol.js).

## Install

It needs Android 10 or later. Get the latest APK from [ilyaradchenko.com/apps/pearpin](https://ilyaradchenko.com/apps/pearpin), open it on the phone and allow installs from that source. (A test build from any green run under Actions, the `pearpin-apk` artifact, works too.) With USB debugging on, `adb install pearpin-*.apk` also works.

On first start, allow location (and notifications). Two optional settings make sharing more reliable:

- **Allow all the time** (location): sharing starts again on its own after the phone restarts.
- **Battery: unrestricted**: Android won't stop pearpin in the background.

The app shows a card for each one it is missing.

**Updates.** The app updates itself from ilyaradchenko.com (see [Releases and auto-updates](#releases-and-auto-updates)). A new version shows as a banner in the app, never as a notification. Turn auto-install off, opt into beta releases, or check by hand, under ⋮ → Updates.

## Develop

You need Node 20 or later.

```bash
npm install
npm test             # the shared core on a local HyperDHT testnet
```

**Try it with one phone.** `fake-friend` is a pretend friend in the terminal that walks in circles:

```bash
npm run fake-friend                               # shows an invite QR; scan it in the app
npm run fake-friend -- pearpin1:…                 # or pair with the app's code
npm run fake-friend -- --at 40.7128,-74.0060 --name "Test friend"
```

### Screenshots

With an emulator running (an Android 14 Pixel image works) and an APK built:

```bash
npm run screenshots
```

It reinstalls pearpin, pairs it with two fake friends (Ana and Ben), pings back and forth, and saves every screen to `screenshots/`, including the quiet notification shade and a ping notification.

### Build the APK

```bash
npm run android:fetch-bare-kit   # once; downloads the Bare Kit prebuild (~400 MB zip, needs gh)
npm run android:build            # android/app/build/outputs/apk/release/app-release.apk (signed with android/keystore.properties when present)
```

Building needs JDK 17 or later and the Android SDK (`ANDROID_HOME`, or `sdk.dir` in `android/local.properties`). With the phone plugged in, `npm run android:install` installs a debug build.

[.github/workflows/android.yml](.github/workflows/android.yml) runs the tests and builds the APK on every push and pull request, so a change is known to compile, and keeps the APK as an artifact to sideload. Releases don't come from CI (below).

## Releases and auto-updates

Releases are built on your own computer and hosted on [ilyaradchenko.com/apps/pearpin](https://ilyaradchenko.com/apps/pearpin), the same way as Workman's Bible, so no GitHub Actions minutes are used.

1. Bump the version: `npm run android:release` (`patch` by default; or `minor`, `major`, or an exact `1.2.3`, `1.3.0-beta.1`). It edits `package.json`; the Android `versionCode` is derived from it as `major*1_000_000 + minor*1_000 + patch`.
2. Build and publish: `npm run release:publish` (add `--notes "What changed"` for release notes, or `--draft` to publish later from Dashboard → Apps).

[`scripts/publish-release.sh`](scripts/publish-release.sh) builds the signed APK, uploads it to the site as `pearpin-<version>-android.apk`, and publishes the release. It needs the site's `APP_RELEASES_TOKEN`, from the environment or saved once in the macOS keychain:

```sh
security add-generic-password -a "$USER" -s pearpin-releases -w   # prompts for the token
```

On the site, add the app under Dashboard → Apps with the slug `pearpin`. Its page offers the latest APK for download, which is also how people install it the first time.

**Signing.** Phones only install an update signed with the same key as the installed app, so every release must use one long-lived key. Never lose or replace it. Make it once and point `android/keystore.properties` at it (both stay out of git):

```sh
keytool -genkeypair -keystore android/pearpin-release.jks -alias pearpin -keyalg RSA -keysize 4096 -validity 10000
```

```properties
storeFile=pearpin-release.jks
storePassword=…
keyAlias=pearpin
keyPassword=…
```

Without it, builds fall back to the debug key, and `release:publish` warns that the result won't update release installs.

Installed apps check `/apps/pearpin/releases/latest.json` on launch and when they come back to the front (at most hourly). When a newer published release has a `pearpin-<version>-android.apk`, the app shows an update banner, or installs it on its own if **Install updates automatically** is on. Drafts are never offered, and prereleases (versions with a `-`, like `0.3.0-beta.1`) only reach phones with **Beta releases** on, which read `/apps/pearpin/releases.json` instead. Android asks to confirm the first in-app update; from Android 12 on, later ones install without a prompt.

## Limits

- **Both phones need to reach each other.** HyperDHT punches through most NATs, but two phones that are both behind strict (randomizing) carrier NATs may not connect. Wi-Fi on either side usually fixes it. A relay would solve this for good, but there isn't one yet.
- **Updates only flow while both phones are online.** There is no server to hold them, so a friend who is offline sees your newest location when they come back, not your path in between.
- **Map tiles** come from openstreetmap.org (osmdroid caches them). That is the one thing the app fetches from a server, and it never sends your location there, only the map tiles around where you are looking.

## Layout

```
shared/          JS core, runs in Bare (app) and Node (tests)
  pearpin.js       friends, invites, links, location fan-out
  protocol.js      wire frames, invite codes, fix validation
  lines.js         newline-delimited JSON over any stream
android/app/src/main/
  js/app.js        worklet entry: IPC commands ⇄ Pearpin
  java/dev/pearpin/
    PinService.kt  foreground service: worklet, IPC, tracking, notification
    Hub.kt         app-wide state flows + commands to the worklet
    Tracker.kt     LocationManager wrapper (live / background / one-shot)
    ui/            Compose: map (osmdroid), friends list, add friend, onboarding
test/              brittle tests + fake-friend.js
```
