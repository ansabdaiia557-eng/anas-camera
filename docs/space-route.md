# The server route: what exists today

## Verified live, 6 December 2026

Public Real-ESRGAN Spaces on Hugging Face: ten found, three running, seven dead.

Live and usable in shape:
- `guetlzy/Real-ESRGAN-Demo` - `/enhance(image, model_name, outscale, face_enhance)`, models
  x4plus, x4plus_anime_6B, x2plus, animevideov3, general-x4v3. Cleanest API.
- `hockman/real-esrgan-upscaler` - `/process_and_get_output(img)`
- `ok25020/Real-ESRGAN-Restoration` - `/process_image(image_path)`

Protocol the app speaks (Gradio 5):
1. `POST /gradio_api/upload?upload_id=<uuid>` multipart `files` -> Space-side path
2. `POST /gradio_api/call/<endpoint>` `{"data":[{"path":...,"meta":{"_type":"gradio.FileData"}}, ...]}`
3. `GET /gradio_api/call/<endpoint>/<event_id>` -> SSE, the result url arrives in a `data:` line

Observed: upload and job creation accepted, no result inside 110 seconds, twice. Cold start
plus a public queue. Unproven end to end. Next run: same call with a five-minute budget and a
retry, then the per-type sweep.

## Why the CPU alternatives lose

- Termux on the phone: same Snapdragon 720G. 7.5 s per 128x128 on an 8-core desktop CPU, the
  phone is 4-6x slower, so 12 MP is about three hours.
- GitHub Actions (2 cores, no GPU, installs the stack and fetches 33 MB every run): about
  25-30 min for 1.2 MP, over an hour for 12 MP. Also outside GitHub's terms, which scope
  Actions to building and testing the project.
- Codespaces: 120 core-hours/month free, 2 cores, an editor not an endpoint, sleeps.
- Cloudflare Workers AI, Replicate, DeepAI, freeapitools: no upscaler model, paid, or 50
  images a month.

## The decision as it stands

Public Space now (free, no account, no card, shared queue, slow), own Space once his Hugging
Face account is older than 30 days (his own quota, no strangers), local path always as the
fallback. The photo leaves the phone only on an explicit tap and the app says where it goes.

## Public Spaces tested, all dead (6 Dec 2026)

| Space | result |
| --- | --- |
| hockman/real-esrgan-upscaler | upload and job accepted, `event: error` in 0.7 s |
| ok25020/Real-ESRGAN-Restoration | upload and job accepted, `event: error` in 1.9 s |
| guetlzy/Real-ESRGAN-Demo | upload and job accepted, no result in 110 s, twice |

So no public Space is usable as the app's backend today.

## Modal is the route that works

Starter plan: $0, $30 of free compute per month, no credit card, serverless GPU with an HTTPS
endpoint per app, scales to zero when idle. `server/modal_app.py` in this repo deploys the
whole thing with `modal deploy server/modal_app.py`; the phone posts a JPEG and gets a PNG.

Needs one thing from Anas: a Modal account. Then the token comes through a vault link, never
chat, and the per-type sweep runs against the real endpoint.
