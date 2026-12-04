<img src="assets/icon.svg" width="64" height="64" alt="">

# contribution-widget

Created in [T3 Code](https://t3.codes).

An Android home screen widget for anyone's GitHub contributions, styled after augie.gg's activity graph: a day streak, today's count, and the contribution grid.

- **Setup:** adding the widget asks whose contributions to show (a username, `@name`, or profile link), checked against GitHub before saving. Change it later from the app icon or the widget's settings.
- **Data:** the public `github.com/users/<name>/contributions` calendar, no token. This year and last are refetched every 30 minutes and on tap; older years only when the streak runs past them.
- **Tap to refresh:** a ripple spreads from where you tapped (a 12×3 grid of invisible tap zones), wipes the grid to dots, pulses sonar while fetching, then writes the new grid outward from the tap. Frames go to the launcher in strips inside a `ViewFlipper`, which it plays on its own clock at about 30fps instead of one update per frame.
- **Days:** GitHub files each commit under the date in its own timezone offset (your laptop's clock). The widget treats the phone's local date as "today".
- **Streak:** a streak that ran through yesterday stays alive until midnight. Until then the widget shows `0 today` in yellow with the hours left.
- **Sizes:** 4×1 puts the stats beside the grid. At 2 rows or taller the stats sit above it.

```sh
./gradlew testDebugUnitTest installDebug
```
