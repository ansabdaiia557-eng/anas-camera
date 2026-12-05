# The analyst contract (layer 1)

Anas sent three prompt libraries: the universal one, its lighting-aware edition, and the
larger "ultimate" lighting-aware edition. They overlap heavily. This file is the single
contract we build against: one JSON schema, one lighting taxonomy, one per-region
instruction set, one set of preservation rules. The libraries themselves are reference
material, not the prompt - the model gets this contract and the photo, nothing else.

Three layers, kept apart on purpose:

1. **Analyst** (model, optional) - describes and measures the photo, returns JSON only.
2. **Planner** (deterministic Kotlin) - turns that JSON into numbers our pipeline already
   understands. No model decides a parameter value.
3. **Checker** (deterministic, already shipped) - compares the result against the original
   and refuses it when it deviates too far. See `Enhance.pass` / `Enhance.means`.

With no key, or no network, layer 1 is replaced by the on-device measurement we already
have (`Enhance.analyze`), and layers 2 and 3 are unchanged. That is why the local path
keeps working.

## Layer 1 output: strict JSON

```json
{
  "lighting": "low_light_indoor",
  "lighting_confidence": 0.0,
  "subjects": ["book", "table"],
  "regions": [
    {
      "name": "face",
      "present": false,
      "area_pct": 0,
      "targets": { "detail": "low", "smoothing": "none", "saturation": "neutral" },
      "protect": ["skin_texture", "identity"]
    }
  ],
  "measurements": {
    "exposure": "under",
    "contrast": "low",
    "white_balance": "cool",
    "noise": "high",
    "sharpness": "soft",
    "clipping_highlights_pct": 0,
    "clipping_shadows_pct": 0
  },
  "intent": { "preserve_scene": true, "max_brighten_ev": 1.0, "allow_upscale": false },
  "notes": "short free text, not used for parameters"
}
```

Rules for the contract itself:

- Closed vocabulary. `lighting` is one of the 18 classes below. Every field is required;
  unknown values are `null`, never invented.
- `targets` values are `low | medium | high` and `none | light | natural` for smoothing -
  never raw numbers. Numbers come from layer 2 only.
- `intent.preserve_scene` is the master brake: when true, no edit may change the scene's
  character (night stays night, neon stays neon, shade stays shade).
- If the model cannot be pinned to JSON output, wrap it: request JSON, then validate and
  repair locally; on failure fall back to the on-device measurement, never to a guess.

## Lighting taxonomy (from the ultimate edition, 18 classes)

Bright direct daylight, soft daylight, golden hour, blue hour, overcast, open shade,
backlighting, side lighting, front lighting, top lighting, low light / dim indoor,
night / city lights, artificial indoor, mixed lighting, direct flash, haze / fog,
high dynamic range, coloured / neon.

Layer 2 collapses these into four policies, because that is all the pipeline can act on:

| policy | classes | tone | white balance | colour |
| --- | --- | --- | --- | --- |
| `daylight` | bright direct, soft, overcast, front, top, side, HDR | lift highlights, mild gain | partial only | mild vibrance |
| `warm` | golden hour, artificial indoor, direct flash | protect warmth | do not neutralise | keep cast |
| `cool` | blue hour, open shade, haze | neutralise shade only | shade-only correction | reduce shadow chroma |
| `dark` | low light, night, neon, mixed | gain capped 1.18, no lift of black to grey | skip cast estimate entirely | no chroma boost |

The `dark` row is the one that matters most: on a dark frame the cast estimate is
meaningless (there is nothing neutral to measure), so the pipeline must not attempt it.

## Region set and ceilings

Regions the analyst may name: face, eyes, skin, hair, vegetation, sky, water, terrain,
animal, architecture, vehicle, clothing, furniture, electronics, food, materials, text.

Each region carries a ceiling, applied by layer 2:

- **Face / eyes / skin**: sharpening x0.2, saturation x0.65, denoise allowed, smoothing
  `natural` only. Never touch geometry, identity, expression.
- **Text / logos**: no sharpening above x0.5, no colour shift, never re-rendered.
- **Sky**: sharpening x0.5, saturation x0.55, highlight rolloff allowed.
- **Water**: sharpening x0.7, saturation x0.75.
- **Vegetation**: saturation x0.7, sharpening x1.0.
- **Everything else**: no ceiling beyond the global one.

These are exactly the weights already implemented in `Enhance.colorGrade` and
`Enhance.sharpen` for sky, water and vegetation; the analyst adds face/skin/text and the
lighting policy on top.

## Preservation rules (stricter wins)

1. Never change identity, facial geometry, body proportions, pose or expression.
2. Never invent detail the source does not contain. If a frame is soft, it stays soft.
3. Never add, remove or replace objects; never move or reshape what is there.
4. Keep text, logos and symbols byte-identical in appearance; if unclear, leave it unclear.
5. Never turn night into day, neon into white, or shade into sunlight.
6. No beauty filters, no synthetic skin, no artificial HDR, no invented bokeh.
7. Keep composition, perspective and crop. No cropping, ever.
8. Conservative on ambiguity: if two readings are possible, take the smaller edit.
9. Blend every local edit so the frame still reads as one photograph.
10. Never claim resolution or detail the pipeline did not actually produce.

## Where the three libraries disagree, and what I chose

- **White balance.** The universal library says "correct white balance" flatly. The
  lighting-aware editions say "correct unwanted casts while retaining the room's lighting
  character" and "avoid neutralizing intentionally coloured ambient lighting". Chosen: the
  stricter one - partial correction, shade-only, never a full neutralisation. This is also
  what stopped the earlier build from turning a cool street into a blue filter.
- **Skin.** The universal library says preserve skin texture and avoid artificial smoothing;
  the later editions add "reduce noise while preserving pores". Chosen: denoise is allowed
  on skin, smoothing is not. Texture beats cleanliness.
- **Detail / upscaling.** The universal library lists detail recovery and upscaling as
  improvements; all three forbid inventing detail. Chosen: upscaling stays bounded and
  classical (capped, skipped on large frames), and a soft frame is not sharpened harder
  to fake detail. A real AI upscaler is a separate decision, not a parameter.
- **Ambiguity.** The ultimate edition adds "if an area is ambiguous, make conservative
  adjustments"; the earlier two leave it implicit. Chosen: it is now rule 8 above.

## Layer 2 mapping (deterministic, no model)

`lighting` selects the policy row. `measurements` selects the tone curve's gain, lift and
highlight knee inside that policy's caps. `regions[].targets` scale the per-region ceilings.
`intent.max_brighten_ev` caps the gain outright. Nothing else is read; unknown fields are
ignored so a model update cannot silently change our parameters.

## Layer 3 checks (shipped)

Mean R, G, B and mean colour spread, output against input. Any channel mean moving more
than 24 levels, or spread growing 1.8x, rejects the pass and reruns the conservative path;
a conservative pass that still deviates returns the untouched original. This is the layer
that would have caught the green frame.

## Provider notes for layer 1 (verified against live docs, Dec 6 2026)

Checked, not assumed - model names go stale fast:

- **Gemini (Google AI Studio key).** Model IDs currently listed on the live models page
  include `gemini-4-carbon`, `gemini-4-neon`, `gemini-4-hydrogen`, `gemini-3.8-flash`,
  `gemini-3.5-flash-lite`, `gemini-3.1-pro-preview`. `gemini-2.0-flash` is shut down
  (June 1, 2026) and `gemini-4-argon` retires Dec 15, 2026 - do not hard-code anything
  from an older tutorial. Rate limits are per project, not per key, and are measured in
  RPM, TPM and RPD; RPD resets at midnight Pacific. A free tier exists for a limited set
  of models.
- **Groq.** Has a free tier and hosts Llama vision models; its own rate-limit page governs
  RPM/RPD per model.

Still unverified and must be checked before the settings screen ships a default: the exact
free-tier RPM/RPD numbers per model, which of these models accept an image and honour a
strict JSON response format, and whether the free tier is offered in Egypt without a
billing account. Until those three are confirmed, the settings screen ships with an empty
default and an OpenAI-compatible base URL + model field he fills himself, so no assumption
of ours can break his setup.
