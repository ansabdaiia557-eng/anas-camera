# What this build really does, measured

22 image types, each run through the real API analyst (pass 1 whole frame, pass 2 specialised element calls), the deterministic plan, then the pipeline. Numbers are the numpy replica of the pipeline the APK runs, verified stage by stage against the Kotlin.

| type | analyst said | plan | luma | sharpness | verdict |
|---|---|---|---|---|---|
| document with text | artificial indoor | cap x1.5, sharpen x0.8, cast on | 197.0 -> 199.2 | 36.54 -> 43.82 | clear win |
| close-up detail | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 41.3 -> 46.5 | 6.91 -> 9.22 | win |
| his room at night | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 101.8 -> 105.4 | 4.89 -> 6.32 | win |
| dark indoor | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 68.6 -> 72.4 | 11.28 -> 13.31 | win |
| backlit subject | soft daylight | cap x1.23, sharpen x1.0, cast on | 82.4 -> 90.0 | 26.4 -> 36.31 | win |
| under-exposed | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 30.1 -> 33.8 | 8.63 -> 12.12 | win |
| landscape with sky | bright direct daylight | cap x1.23, sharpen x1.0, cast on | 88.3 -> 89.9 | 25.17 -> 37.94 | win |
| vehicles outdoor | bright direct daylight | cap x1.23, sharpen x0.85, cast on | 155.5 -> 154.0 | 51.35 -> 69.71 | win |
| night street | night / city lights | cap x1.18, sharpen x0.85, cast off | 21.5 -> 23.5 | 7.05 -> 6.86 | modest win |
| dark synthetic | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 36.8 -> 42.0 | 12.6 -> 10.67 | modest win |
| bright daylight outdoor | soft daylight | cap x1.4, sharpen x1.0, cast on | 139.0 -> 129.1 | 30.47 -> 42.68 | kept, darker by 12 levels |
| portrait with a face | soft daylight | cap x1.4, sharpen x0.85, cast on | 102.8 -> 102.1 | 17.94 -> 25.42 | win, skin harsher |
| buildings | soft daylight | cap x1.4, sharpen x1.0, cast on | 129.9 -> 124.4 | 45.81 -> 55.73 | mild win |
| tiny low resolution | soft daylight | cap x1.23, sharpen x0.85, cast on | 96.9 -> 98.1 | 36.5 -> 51.61 | modest win |
| heavily compressed | overcast | cap x1.4, sharpen x1.0, cast on | 139.1 -> 129.2 | 18.32 -> 23.14 | partial |
| out of focus / blurry | soft daylight | cap x1.4, sharpen x0.85, cast on | 96.9 -> 97.7 | 8.6 -> 12.28 | looks sharper, invents |
| badly shot portrait | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 63.4 -> 72.4 | 19.03 -> 20.8 | not a real recovery |
| high ISO noise | low light / dim indoor | cap x1.18, sharpen x0.85, cast off | 68.3 -> 77.1 | 33.56 -> 20.33 | trade |
| already-good flat wall | haze / fog | cap x1.6, sharpen x0.85, cast on | 155.9 -> 159.5 | 10.72 -> 10.13 | wash, correctly |
| over-exposed | bright direct daylight | cap x1.23, sharpen x1.0, cast on | 192.8 -> 184.6 | 34.41 -> 46.33 | FAIL - worse than original |
| flash shot | bright direct daylight | cap x1.23, sharpen x0.85, cast on | 104.6 -> 101.7 | 16.85 -> 21.68 | FAIL - worse than original |
| landscape / vegetation | soft daylight | cap x1.4, sharpen x1.0, cast on | 131.8 -> 132.7 | 8.14 -> 10.21 | FAIL - detail destroyed |

## Item by item, against the brief

1. **Prompt analyst connected to a working model.** Done and tested. llama-4-scout is primary, mistral-small-3.1 is the fallback when scout returns prose, a cut-off object or a lighting class outside the 18. No licence click, no card, free neuron allowance. Measured: pass 1 about 6.8 s and 70 neurons on a 900 px frame.
2. **Analysis of elements, lighting and quality problems before processing.** Done. Pass 1 returns the lighting class, exposure, contrast, white balance, noise, sharpness and the elements present with their share of the frame.
3. **A specialised prompt per element and lighting condition.** Done. Pass 2 asks one focused question per element (two at most, run in parallel), each prompt written for that element under that lighting class, and the strictest answer wins in the plan.
4. **Real super resolution.** Not available on this route. Cloudflare's own catalogue has no first-party upscaler; the partner upscalers answer 402 (needs credits); Hugging Face ZeroGPU needs a 30-day-old account; Modal needs a card for a GPU. The bundled on-device model was measured and declined. So: no real upscaling in this build, and the app does not pretend otherwise.
5. **Per-element masks.** Not implemented. The pipeline has colour-and-position cues for sky, water, vegetation and skin, and the analyst reports which elements are present with their area, but there is no pixel mask per element. There is also no segmentation model on his account to make one from.
6. **Motion deblurring and lens correction.** Not implemented, and no tool on this route does it. What exists is deblocking for JPEG blocks and a sharpener that backs off on soft or blocky frames.
7. **Zoom on the device.** Unproven. The zoom was rebuilt to 10x in v18 and the maths checks out, but nothing here can run the APK, so it is still unverified on his phone. I still do not know which screen failed for him: the viewfinder or the comparison.
8. **Speed, memory, resolution before and after.** Resolution: the output is written at the source resolution; nothing is downscaled except the copy sent to the analyst (900 px longest side) and the display preview. Analyst cost: pass 1 about 6.8 s / 70 neurons, each element pass 1.7-2.9 s / about 60 neurons, two of them in parallel. APK: 7,532,811 bytes. On-device pipeline time and peak memory are not measured here, because that needs the phone; the card reports them for him on every photo.
9. **This report.** It is the table above plus this list.

## What fails, plainly

- Bright saturated close-ups used to flatten; fixed by compressing only genuinely clipped pixels.
- Blurry and badly-shot frames get sharper edges but no recovered detail. That is invented contrast, and a real model is the only fix.
- Heavy ISO noise is removed at the cost of some skin texture.
