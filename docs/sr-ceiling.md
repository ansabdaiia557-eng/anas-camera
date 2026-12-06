# The super-resolution ceiling, measured on his own photo

Input for everything below: `/downloads/image-39ab2fc4.jpg`, 705x800, his own night frame.
The analyst calls it low light, underexposed, low contrast, cool, noisy, soft, with the face
at 40 percent and every element at detail=low. Its own note is "blurry image".

All figures are from runs, on CPU, in this environment. None of them is a phone measurement.

## Small models against plain Lanczos

4x output, same face crop at 100 percent, sharp = mean |Laplacian|, noise = |pixel - 5x5 blur|.

| model | weights | time | sharp | noise |
| --- | --- | --- | --- | --- |
| Lanczos 4x | - | 0.13 s | 0.68 | 0.17 |
| ESPCN 4x | 100 KB | 0.90 s | 0.72 | 0.18 |
| FSRCNN 4x | 41 KB | 1.11 s | 1.04 | 0.29 |
| FSRCNN-small 4x | 11 KB | 0.52 s | 1.36 | 0.38 |
| ESPCN 2x (2x output) | 86 KB | 0.66 s | 1.08 vs Lanczos 0.94 | 0.29 vs 0.27 |

Verdict: none of them recovers structure. ESPCN behaves like a smoothing upscaler and lands on
top of Lanczos. FSRCNN and FSRCNN-small score "sharper" only because they amplify grain: the
noise figure doubles and triples and the speckle is visible in the crop. At 100 percent the eye
is still a soft ramp in every one of them. No small model ships.

LapSRN 4x (2.7 MB) did not complete in the 2 GB test box. EDSR 4x (38 MB) was not run: it is
far too heavy to ever run on this phone.

## The 33 MB GAN that was bundled in build 17

Real-ESRGAN x4plus, RRDBNet, 23 blocks, 64 features. In build 17 it was
`models/realesrgan-x4plus.bin` plus `.param` in ncnn format, 33.4 MB of weights, and that build's
APK was 47,714,613 bytes.

Run on his frame at 4x, eye region, 100 percent:

| | sharp | noise |
| --- | --- | --- |
| original (4x blocks) | 0.84 | 0.30 |
| Lanczos 4x | 0.76 | 0.19 |
| Real-ESRGAN x4plus | 3.05 | 0.66 |

Four times the acutance of the original and 3.5 times the grain. Nothing in the source carries
that much detail, so a large part of it is drawn.

What is genuinely from the source: the brow line, the eye socket shape, the crease to the right
of the eye and the cheek shading all track the original, rendered as clean edges instead of soft
ramps. That part is real, just hardened.

What is invented: the eye is rendered as a solid black almond with a hard boundary where the
source has a soft dark blob, and the skin gets a fine mottled texture that is not in the frame.
That texture is the noise figure going from 0.19 to 0.66. It is a plausible surface painted over
pixels that were never captured, and at 4x it reads as detail.

It does not invent a different face and it does not conjure lashes or an iris. On a frame this
degraded, that is the ceiling: real edges recovered, texture invented.

## Two traps worth keeping

1. The ESPCN `.pth` checkpoints from the Lornatang release load cleanly into that repo's own
   architecture and still produce a near-black frame on this photo (output mean -1.85 where the
   input was 0.22). Flat-patch response, ReLU instead of Tanh, and three input normalisations
   were all tried and none of them fixed it. The working numbers above come from the OpenCV
   `.pb` weights. If this ever goes to a device, use `.pb` or an ONNX export, never those `.pth`
   files.
2. Tiling at 128 px with a 10 px pad leaves visible seams with RRDBNet: the seams inflate the
   sharpness metric and show up as blotches in flat areas. The crop reported above comes from a
   single untiled 280x180 window, 18.8 s. Any tiled run needs a pad large enough that the seams
   are invisible before its numbers mean anything.

## What this says about the engine

No restoration model turns this frame into a detailed photograph, because the detail is not in
the sensor data. The honest paths are capture-time (multi-frame stacking, which is what actually
reduces noise and recovers real detail from the same sensor) and a conservative pipeline that
does not pretend. Any model that looks impressive on this frame is inventing, and that has to be
his choice with the cost and the risk on the label, not a hidden default.

## SwinIR-M x4 GAN, same window, same crop

SwinIR-M (realSR, `003_realSR_BSRGAN_DFO_s64w8_SwinIR-M_x4_GAN.pth`, 66.9 MB), run on the same
280x180 untiled window.

| | time | sharp | noise |
| --- | --- | --- | --- |
| original | - | 0.84 | 0.30 |
| Lanczos 4x | - | 0.76 | 0.19 |
| Real-ESRGAN x4plus (33.4 MB) | 18.8 s | 3.05 | 0.66 |
| SwinIR-M x4 GAN (66.9 MB) | 35.3 s | 3.46 | 0.78 |

SwinIR scores marginally higher and is twice as slow. Both harden the eye boundary and paint a
skin surface that is not in the frame; SwinIR paints more of it (noise 0.78 against 0.66). On this
frame neither is a recovery, so the choice between them is not a quality question: Real-ESRGAN is
the better device candidate because it is half the time and a third of the weights.
