# Icons

Plain SVGs of the Pixel app's icons, for the Mac and the extension to use so all three look alike (SUITE-SPEC §8).
Every icon is a 20 × 20 view box drawn with a 1.6 stroke, round caps and joins, in `currentColor`.

- `tab-*`: the five bottom tabs (Today, Rules, Protection, History, Settings).
- `rule-*`: the row icons used for kinds of rule and setting (app, clock, lock, moon, web and so on).
- `device-*`: one per device kind in the device files (`mac`, `android`, `chrome`, `edge`, `firefox`). These are plain
  shapes, not the makers' logos.

Made from `android/app/src/main/res/drawable/ic_nav_*.xml`, `ic_r_*.xml` and `ic_d_*.xml`; the device icons were drawn
for this set and added to the app as `ic_d_*`.
