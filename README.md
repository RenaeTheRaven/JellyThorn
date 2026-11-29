<h1 align="center">JellyThorn</h1>
<h3 align="center">A dual-screen Jellyfin client for the AYN Thor</h3>

<p align="center">
<img alt="JellyThorn on the AYN Thor: browsing on the top screen, the highlighted film's details on the bottom" src="docs/screenshots/browse.png" width="680"/>
</p>

JellyThorn is an unofficial build of [Jellyfin for Android](https://github.com/jellyfin/jellyfin-android) made for the
AYN Thor's two screens and built-in controller. The top screen gets a console-style look inspired by the
[Jelly5](https://github.com/02dnot/Jelly5) PS5 client; the bottom screen is never left on the launcher:

- **Browsing:** the highlighted title's backdrop, logo, year, rating, runtime, community and critic scores,
  genres, synopsis and cast with photos. With nothing highlighted, a clock.
- **Playing:** a Now Playing panel with artwork, a progress bar you can scrub, transport buttons, audio /
  subtitle / speed pickers, Skip intro and Stop. The picture stays clean on the top screen.
- **Typing:** every text box, including the server address on first launch, opens a keyboard on the bottom
  screen instead of covering the top one. Type by touch or with the controller.

<p align="center">
<img alt="Playing a film: the picture on top, Now Playing controls on the bottom" src="docs/screenshots/playing.png" width="560"/>
<img alt="Signing in: the on-screen keyboard on the bottom screen" src="docs/screenshots/keyboard.png" width="560"/>
</p>

## Install

Download the APK from [Releases](../../releases) and install it (for example `adb install JellyThorn-*.apk`).
It installs next to the official Jellyfin app (package `org.jellyfin.mobile.thor`), so you can keep both.

Made and tested on the AYN Thor (Android 13). It runs on other Android devices too; the bottom-screen
features need a second display.

## Controls

Buttons use Nintendo-style names by position (B = bottom, A = right, Y = left, X = top), and a PS4/PS5 pad
works the same way (✕ = B, ○ = A, □ = Y, △ = X). The left stick works as a D-pad.

| | Library | Video player | Keyboard |
|---|---|---|---|
| D-pad | move | ←/→ seek 10 s, ↑/↓ controls | move |
| B | select | play / pause, Skip intro | type key |
| A | back | hide controls, then back | close |
| Y | sort / filter | audio track | delete |
| X | search | subtitles | space |
| L / R | previous / next tab | previous / next chapter | move text cursor |
| ZL / ZR | A–Z jump | seek (hold to speed up) | symbols / shift |
| + | item menu | show / hide controls | enter |

## Building

JDK 17 and the Android SDK, then:

```sh
KEYSTORE_FILE=… KEYSTORE_PASSWORD=… SIGNING_KEY_ALIAS=… SIGNING_KEY_PASSWORD=… \
  ./gradlew :app:assembleProprietaryRelease -Pjellyfin.version=0.1.0
```

`./gradlew :app:assembleProprietaryDebug` builds a debug copy (`org.jellyfin.mobile.debug`) that installs alongside.
The JellyThorn parts live in `app/src/main/java/org/jellyfin/mobile/companion/` (bottom screen),
`app/src/main/assets/native/jelly5.css` / `jelly5.js` (look and controller shortcuts) and
`app/src/main/java/org/jellyfin/mobile/utils/GamepadInput.kt` (controller).

## Credits and licence

- [Jellyfin for Android](https://github.com/jellyfin/jellyfin-android) by the Jellyfin team, which this is built on.
- The look is inspired by [Jelly5](https://github.com/02dnot/Jelly5) by 02dnot; no code from it is used.
- [Inter](https://rsms.me/inter/) by Rasmus Andersson, under the SIL Open Font License (`app/src/main/assets/native/Inter-LICENSE.txt`).

JellyThorn is not affiliated with or endorsed by the Jellyfin project or AYN. Licensed under the
GNU General Public License v2.0, like Jellyfin for Android (see [LICENSE.md](LICENSE.md)); the JellyThorn
additions are GPL-2.0-or-later.
