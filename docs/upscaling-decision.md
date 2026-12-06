# Real upscaling: the state of the decision

Anas wants larger output resolution, not same-size cleanup. The measurement that matters is
therefore the model's 4x output at its true size against a plain Lanczos 4x of the same crop,
judged on detail and cleanliness. Measured with the original PyTorch weights (verified value
for value against `models/realesrgan-x4plus.bin`).

## Per type, 128 px crop, 4x output

| type | plain 4x sharpness | model 4x sharpness | verdict |
| --- | --- | --- | --- |
| portrait | 2.56 | 5.08 | clear win |
| vehicles | 8.86 | 21.00 | clear win |
| bright day | 6.32 | 20.66 | clear win |
| document | 4.80 (edges 4.02) | 5.18 (edges 13.10) | clear win |
| heavily compressed | 2.79 | 4.23 | biggest win: blocks become clean detail |
| dark indoor | 1.94 | 2.14 | win, stays dark |
| his room photo | 0.75 | 1.37 | win |
| low contrast wall | 0.92 | 0.50 | metric says loss, picture says win: the plain side is grainy, the model side is clean. Sharpness counts noise as detail. |
| plants, sky, buildings | flat | flat | wash; sky darkens about 8 levels |

## What the phone can reach

7.5 s per 128x128 on a fast 8-core desktop CPU; the Snapdragon 720G is roughly 4-6x slower
per pixel.

- 0.1 MP in, 0.4 MP out: about 1 minute
- 0.25 MP in, 1 MP out: about 4 minutes
- 1 MP in, 4 MP out: about 16 minutes
- 12 MP in, 48 MP out: about 3 hours, not possible

## Open decision

1. Real 4x for small photos only (under about 0.3 MP), full size frames refused with a plain
   explanation. APK 47.7 MB (measured in build 17, up from 7.5 MB).
2. The small anime-video model (1.25 MB, 8-10x less work) for a faster, weaker result.
3. Upscaling on the analyst side for full-size frames.

Recommendation sent: 1 plus 3. Nothing built; `modelEnabled = false` in MainActivity, the
weights sit in `models/`, and the two gradle blocks for the native build are commented out.
