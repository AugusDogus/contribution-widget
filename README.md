<div align="center">
  <img src="assets/icon.svg" alt="" width="96" height="96">
  <h1>Contribution Widget</h1>
  <p>Your GitHub contribution graph, day streak and today's count on your Android home screen. Android 10 and later.</p>
  <p><a href="https://github.com/AugusDogus/contribution-widget/releases/latest">Download APK</a> · <a href="#use-it">Get started</a> · <a href="https://augusdogus.github.io/contribution-widget/media/demo.mp4">Play demo</a></p>
  <a href="https://augusdogus.github.io/contribution-widget/media/demo.mp4">
    <picture>
      <source media="(prefers-reduced-motion: reduce)" srcset="docs/media/demo.png">
      <img src="docs/media/demo.webp" width="960" alt="The widget shows a 343 day streak, 95 contributions today and the graph from June to November. A tap on the right of the graph wipes it to dots with a white ripple from the finger, a pulse runs while it fetches, and the graph writes back in from the tap. A tap on the left does the same from there. Play the demo.">
    </picture>
  </a>
</div>

The colors and shading follow the activity graph on [augie.gg](https://augie.gg). Tap the widget to refresh it: the graph ripples away from your finger, pulses while GitHub answers, then writes itself back in.

## Use it

1. **Install.** Download `contribution-widget.apk` from [Releases](https://github.com/AugusDogus/contribution-widget/releases/latest) and open it on your phone. Allow installs from your browser if Android asks.
2. **Add the widget.** Long-press an empty spot on your home screen, tap **Widgets**, then **Contributions**, and add **GitHub activity**.
3. **Choose an account.** Enter a GitHub username, `@name` or profile link and tap **Save**. The widget checks the name with GitHub before saving it.
4. **Tap to refresh.** The widget refreshes every 30 minutes on its own. Tap it to refresh now.

To show a different account, open **Contributions** from your app drawer or the widget's settings.

## What it shows

- **Day streak:** days in a row with at least one contribution. A streak that ran through yesterday stays alive until midnight. Until then the widget shows `0 today` in yellow with the hours left.
- **Today:** contributions on the phone's local date. GitHub files each commit under the date in its author's timezone, so a late-night commit from a computer in another timezone can count toward a different day.
- **The graph:** as many weeks as fit, shaded by how each day compares with your active days over the past year.
- **Sizes:** at 4×1 the stats sit beside the graph. At two rows or taller they sit above it.

The numbers come from the public contribution calendar on each GitHub profile, so there's no sign-in or token. Private contributions count only if the profile is set to show them.

## Build

With JDK 17 and the Android SDK (API 36) installed, run `./gradlew testDebugUnitTest assembleDebug`. The APK is under `app/build/outputs/apk/debug/`.

<details>
<summary>How the animation works</summary>

A widget can't run its own drawing code. The app draws the frames ahead of time and sends them to the launcher as a strip, which the launcher flips through on its own at 30 frames a second. Each hand-off from one strip to the next can stall for a moment, so each part of the animation fits in one strip: the wipe after a short opening strip, the pulse as one strip that loops for as long as GitHub takes, and the reveal.

The launcher limits how much bitmap memory one update can carry. To fit a whole wipe or reveal, each frame is two alpha masks that the launcher tints, one with the accent color and one with white, which is half the size of a full-color frame. The pulse needs only the white mask. Android doesn't publish the limit, so the app starts with a cautious guess and learns the exact number from the first update Android rejects.

Taps land on a 12×3 grid of invisible tap zones, which is how the ripple starts from your finger. Each refresh runs in a short foreground service, so a tap during an animation is ignored instead of queuing another one.

</details>

<details>
<summary>Tests and device checks</summary>

Unit tests cover the calendar parser, the streak and today rules, percentile shading, username parsing, the ripple's timing and look, splitting colors between the two masks, and reading the launcher's limit from its error message. The animation was checked frame by frame in screen recordings on Android 16 emulators, and on a Pixel 8 Pro running Android 17.

</details>
