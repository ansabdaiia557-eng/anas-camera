---
title: Anas Upscale
emoji: 🔎
colorFrom: gray
colorTo: gray
sdk: gradio
sdk_version: 5.0.0
app_file: app.py
pinned: false
short_description: Real-ESRGAN upscaling for the Anas Camera app
---

# Anas Upscale

Serves Real-ESRGAN (x4plus and the general v3 model) to the Anas Camera app on Hugging Face
ZeroGPU. The app sends one photo, on an explicit tap, and gets the upscaled file back.

Endpoint used by the app: `POST /gradio_api/call/upscale`, then `GET /gradio_api/call/upscale/<event_id>`.
Inputs: image, scale (2 or 4), model name, denoise strength. Output: one image file.

No prompt, no parameters chosen by a model: this is pixels only.
