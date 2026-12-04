<img src="assets/icon.svg" width="64" height="64" alt="">

# contribution-widget

Created in [T3 Code](https://t3.codes).

An Android home screen widget for [augusdogus](https://github.com/augusdogus)'s GitHub contributions, styled after augie.gg's activity graph: a day streak, today's count, and the contribution grid.

- **Data:** the public `github.com/users/augusdogus/contributions` calendar, no token. This year and last are refetched every 30 minutes and on tap; older years only when the streak runs past them.
- **Tap to refresh:** a ripple spreads from where you tapped (a 12×3 grid of invisible tap zones), wipes the grid to dots, pulses sonar while fetching, then writes the new grid outward from the tap.
- **Days:** GitHub files each commit under the date in its own timezone offset (your laptop's clock). The widget treats the phone's local date as "today".
- **Streak:** a streak that ran through yesterday stays alive until midnight. Until then the widget shows `0 today` in yellow with the hours left.
- **Sizes:** 4×1 puts the stats beside the grid. At 2 rows or taller the stats sit above it.

```sh
./gradlew testDebugUnitTest installDebug
```
