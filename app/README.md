# RM64 Cocos host

The Creator 3.8.8 project starts at `assets/Launch.scene` with scene UUID
`14d0c67a-8cb9-4aa0-a05b-d5342d44f74f`. The smoke page uses a system font,
a solid camera background and a single 1280×800 preview layout. Product
layout for the tablet and phone aspect ratios belongs to L01.

`assets/scripts/LaunchSmoke.ts` reports the platform after the first
rendered frame. On Android it calls the Classic connector and reports
the actual version. On Web the platform bridge is unavailable by design.

```text
[RM64_P0B_LAUNCH] platform=android classicAbi=3
[RM64_P0B_LAUNCH] platform=web classicAbi=not-linked
```

An Android bridge failure reports `[RM64_P0B_BRIDGE_FAILED]`. ABI 3 on
this page identifies the scaffold connector. Session preparation and play
arrive in K02 and K05.

## Android mode entry and PaPa presentation

The Android launch scene presents the six-card mode page using the source
layout and atlas from 1.8.4-personal. The PaPa card enters the private shared
catalog, chart details, item confirmation and the PaPa session. The other
cards await their mode routes. Manual play is available in both Android
build profiles. Automatic replay is a dev-only acceptance route, with a
separate test database.

The mode page also opens Android's file picker for a single-song ZIP. The
package accepts one MP3 and one or more supported native charts, named
`*_Papa_{Easy,Normal,Hard}.mde` or `*_{4,5,6}k_{ez,nm,hd}.imd`. Include
`cover.png` or `background.png` (or the corresponding `.jpg`) for optional art.
The chart suffix selects the independent parser. Imports update
`files/library/RM-library.sqlite` and keep media under `files/library/res/`.
Existing song, chart, default slot and run identities are retained. An exact
reimport can restore missing registered media. Additional charts for an
occupied slot are registered and preserve the current default.

[`assets/resources/papa/layout.json`](assets/resources/papa/layout.json)
records the source members, hashes and coordinates for the mode page, HUD,
pause and result controls. [`OriginalPage.ts`](assets/scripts/OriginalPage.ts)
binds those coordinates and atlas frames. The displayed score, life and star
state come from the PaPa HUD API. Frozen result fields drive completion and
failure presentation. The local record view and share preview are local
routes. Full result animations, the role presentation layer and online rank
integration have separate acceptance work.

Use the [build entry](../bridge/jsb/README.md) for exports and packaging.
The builder stages the Cocos project, generates the Android project and
packages the independent Classic and PaPa JNI libraries.
