# The regression set

Every build is held to the same eleven photographs, one per class that broke something or
could break something. Tuning that helps the night shot and hurts the page is overfitting,
and this is where that shows up before he sees it.

    python3 tools/regress.py              # current candidate
    python3 tools/regress.py --baseline   # v6, the build that shipped on 6 Dec

The set lives in `regress-set/`. Three frames are committed (his dark indoor shot, a dark
indoor frame at the 16% luma the app measured on it, and a daylight street); the portrait
and the fog are fetched from Wikimedia Commons on first run; the page and the heavily
compressed frame are generated, so they are identical on every machine.

Per photo the harness records mean RGB, colour spread (mean per-pixel max-min channel
spread: how colourful the frame is), acutance, a flat-area noise figure that ignores the
8-pixel block seams, and a blockiness ratio (edge energy on the JPEG grid over edge energy
beside it).

## v8, the build that fixes the dark path

| photo | class | mean RGB in | mean RGB out | spread | acutance | noise | blockiness |
|---|---|---|---|---|---|---|---|
| dark_indoor | his headphone shot, night | 72.6, 67.7, 62.4 | 69.8, 66.0, 60.7 | 12.2 → 11.2 | 3.22 → 3.71 | 0.53 → 0.58 | 1.80 → 1.81 |
| dark_synth | night at 16% luma | 39.8, 37.1, 27.6 | 57.5, 55.6, 45.5 | 13.5 → 13.0 | 5.50 → 6.07 | 2.51 → 1.92 | 1.05 → 0.80 |
| bright_day | daylight street | 150.3, 140.6, 101.2 | 137.8, 130.0, 90.4 | 51.7 → 50.0 | 10.99 → 15.58 | 1.65 → 1.36 | 1.14 → 0.91 |
| portrait | skin and eyes | 122.1, 97.3, 80.1 | 118.1, 98.0, 79.3 | 49.3 → 45.6 | 5.44 → 7.71 | 1.10 → 1.11 | 1.15 → 0.95 |
| document | book page | 202.9, 196.6, 184.1 | 202.9, 197.9, 183.4 | 18.4 → 19.8 | 11.11 → 12.38 | 0.77 → 0.81 | 1.03 → 0.97 |
| low_contrast | fog | 138.6, 159.4, 184.3 | 139.3, 164.3, 188.8 | 46.8 → 50.2 | 4.40 → 3.47 | 2.19 → 1.36 | 1.29 → 0.93 |
| compressed | quality 7 JPEG | 149.8, 140.9, 101.5 | 136.9, 130.3, 90.0 | 50.2 → 48.9 | 5.23 → 6.84 | 0.26 → 0.27 | 3.26 → 2.74 |
| plants | foliage | 126.7, 149.6, 55.3 | 128.9, 148.8, 59.9 | 101.0 → 96.5 | 2.85 → 3.35 | 0.97 → 0.94 | 1.36 → 0.95 |
| sky | sky and water | 70.6, 92.1, 114.9 | 69.8, 91.5, 111.3 | 54.5 → 50.7 | 9.88 → 14.34 | 1.08 → 1.04 | 1.10 → 0.89 |
| buildings | facade | 127.4, 131.1, 131.1 | 119.7, 122.9, 121.7 | 30.6 → 28.5 | 16.63 → 19.19 | 2.61 → 2.07 | 1.09 → 0.95 |
| vehicles | street, cars | 144.3, 159.1, 166.4 | 139.1, 154.6, 162.1 | 47.2 → 46.9 | 21.30 → 29.39 | 0.96 → 0.88 | 1.01 → 0.86 |

What each class has to hold, checked by the harness itself:

- dark: noise not up, and the frame must not be a flat lift (mean at most doubled)
- document: paper stays light, type stays crisp
- portrait: skin not blown
- bright: fewer than 2% of pixels clipped
- low contrast: contrast added
- poor quality: blockiness down 10%, structure up 5%, noise not up
- every class: at least 85% of the colour spread kept

## What the numbers do not prove

They are measured on a numpy mirror of the Kotlin, not on the phone. The mirror implements
the same stages in the same order, but a mirror can drift from the app, so the app prints
its own processing time on the result card and the pipeline decides per photo whether it
improved anything at all (see `Enhance.run`).

## v10: the guard stops throwing away the full path

His night room came back as the fallback copy, not the full one. Two reasons, both fixed:

- the guard's "dark frame" test used the mean. A room with a bright doorway has a mean
  near mid-grey, so the frame was judged as a bright one and held to an absolute
  brightness limit it could never meet after a real lift. Dark is now read from the median.
- the saturation-explosion test fired on frames that had almost no saturation to begin
  with. It now needs an absolute gain of five points as well as a 1.5x ratio.

The guard no longer looks at how far brightness moved at all. It fails a result for hue
drift, for colour exploding, for losing 30% of its structure, or for lifting the black
point into a veil. A night frame that keeps its hue, its detail and its blacks may take as
large a tone change as the scene needs.

Re-measured on the set after the change, every class still passes; the dark frames now take
the larger lift they were being denied (his dark shot 69.8 to 76.3 on the same frame,
the 16% frame 57.5 to 58.5, the portrait +1, the page unchanged).

## Tried and rejected: local contrast for flat walls

His room came back with flat walls. Two attempts, both measured, both rejected:

1. Boosting detail across low-contrast frames (a stronger unsharp where the frame's
   spread is low). Grain went up everywhere - the page 0.77 to 1.02, the portrait 1.10 to
   1.23 - and the wall gained grain, not texture.
2. CLAHE on the luma, eight tiles, clip 2.0, blended at 0.6. Local contrast rose 40-100%
   on every frame and the noise figure rose 60-85% with it, including the fog (3.46 to
   6.39). On a wall that is mostly grain, equalising the histogram amplifies the grain.

The conclusion is not "local contrast is bad", it is that it cannot run on the raw luma.
It needs a base/detail split over an already-denoised luma (bilateral or guided), with the
strength tied to the measured noise of that region. That is the next piece of work, and it
gets tested against the room frame once the original arrives.

## The bundled super-resolution model, measured (build 17)

Build 17 shipped Real-ESRGAN x4plus (33.4 MB, ncnn, tiled at 128 px) and a 35% blend into the
classical result. It was measured on crops of his room photo against the classical pipeline,
using the exact network: 4x output, scaled back to the crop size, then the same metrics.

| crop | | luma | sharpness (mean abs gradient) |
| --- | --- | --- | --- |
| 256 centre | original | 105.9 | 2.19 |
| | model | 106.3 | 1.85 (-15%) |
| | classical | 100.8 | 3.84 (+75%) |
| | classical + model 35% | 102.7 | 3.04 |
| 256 darkest | original | 48.6 | 1.24 |
| | model | 48.3 | 1.04 (-16%) |
| | classical | 54.8 | 2.08 (+68%) |
| | classical + model 35% | 52.5 | 1.61 |

The 128 px crops showed the same pattern. Two conclusions, both load-bearing:

1. The model does not lift a dark frame. Luma 48.6 to 48.3 is nothing, which is the same
   complaint that killed the earlier builds, now coming from a real network.
2. A super-resolution generator produces smooth output. Scaled back to the original size it
   throws away acutance the original had, and mixed into the classical result it drags the
   classical sharpness down by about a fifth on the dark area.

This is the model's best case: the crops were fed at full resolution. In the app the model has
to run on a proxy below native resolution, so it can only be softer than this.

Cost: the same 256x256 crop (0.065 MP) took 38 s on a desktop CPU. His 12 MP frame is 185x
that, so a full-frame run is roughly two hours of desktop CPU, and the Snapdragon 720G is
slower still. The app measured one tile first and shrank the proxy to fit a 30 s budget, which
is why the shipped behaviour was a model running on a resolution too small to matter.

Decision: the model is out of the app and out of the APK (`models/` at the repo root,
`src/main/cpp` retained, `modelEnabled = false` in MainActivity). The APK went back to its
classical size. The path back is one line plus the two gradle blocks, once there is a model
that wins this table.
