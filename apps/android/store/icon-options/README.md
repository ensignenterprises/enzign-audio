# Icon options (drafts, not chosen)

**Drafts for the owner to pick from.** The app still ships the current teal
waveform (`app/src/main/res`, `../draft/`). Nothing here is built into the app.

`preview-current-a-b.png` puts the three side by side. Its rows show:

1. the 512 x 512 Play icon;
2. the launcher icon under a circle mask, at 192 px, at real 48 px, and at 48 px
   enlarged 2x without smoothing;
3. the 1024 x 500 feature graphic.

| Option | Look |
| --- | --- |
| Current | Teal ground, mint bars with one peach bar. Matches the desktop icon in #18. |
| A, Blueprint | Warm near-black ground. Gold square-cap bars stand over a dimension line with end ticks. The Play icon adds a faint 24 px grid; the launcher layer has none. The feature graphic keeps the grid to a figure panel, with corner registration ticks and a bold sans title (Liberation Sans as a stand-in for Archivo). It uses Blueprint's drafting devices on Warm colours, so it is a hybrid. |
| B, Warm | Warm near-black ground and Lucide's `audio-lines` in gold with round caps, the same glyph the app uses for "now playing". Serif title, using Noto Serif as a stand-in for Newsreader. |

Colours come from the Warm tokens:

- `paper` `#12100D` for the ground;
- `accent` `#D9A35B` (gold) for the mark;
- `ink` `#F1EBE1` (ivory) for the title;
- `grid` `#1A1713` for the grid;
- `line` `#2E2923` for the panel rule;
- `line-strong` `#6E6557` for the ticks.

Both options share one caveat: the near-black ground is about 1.1:1 against a
black wallpaper, so the icon's outline disappears there and only the gold mark
shows (8.5:1 on the ground). The teal ground is 1.6:1.

Safe-zone margins, measured on the 108 dp canvas (the limit is 33 dp from the
centre): A reaches 30.7 dp, B reaches 27.2 dp.

## Files per option (`a-blueprint-*`, `b-warm-*`)

- `icon-512.svg` / `.png`: Play Console app icon.
- `feature-graphic-1024x500.svg` / `.png`: Play Console feature graphic.
- `adaptive-foreground-108.svg` and `adaptive-monochrome-108.svg`: launcher
  layers on the 108 dp canvas, with every stroke inside the 66 dp safe circle.
  The background layer is the flat ground colour.

## To adopt one

1. Copy its PNGs over `../draft/icon-512.png` and
   `../draft/feature-graphic-1024x500.png`.
2. Port the foreground and monochrome SVG paths into
   `app/src/main/res/drawable/ic_launcher_foreground.xml` and
   `ic_launcher_monochrome.xml`.
3. In `values/ic_launcher_colors.xml`:
   - set `ic_launcher_background` to `#12100D`;
   - set `ic_launcher_wave` to `#D9A35B`;
   - remove `ic_launcher_accent`, since both options are a single gold.
