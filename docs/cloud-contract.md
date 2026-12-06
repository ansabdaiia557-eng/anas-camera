# App ⇄ cloud backend contract (v1)

Written from the app side. The app is the client; this is exactly what it will send and what
it needs back. Anything not written here is not required by the app.

## Why it exists

The phone cannot run a real super-resolution or deblur model at camera resolution. The app
asks a backend for pixels only. The analyst (the vision model that decides the numbers) stays
on the Workers AI route, because it answers in seconds and costs nothing; this contract is
only for the heavy pixel work.

## Endpoint

    POST {base}/v1/upscale
    Content-Type: multipart/form-data

Fields, all required unless marked:

| field | value |
|---|---|
| `image` | the JPEG bytes, file part, filename `in.jpg` |
| `task` | `upscale` or `deblur` |
| `scale` | `2` or `4` (ignored when `task=deblur`) |
| `max_side` | longest side the client will accept back, in pixels |
| `client_version` | the app version string, for logs |

Header:

    X-App-Key: <the user's own key for this backend>

The key lives on the phone only. It is never bundled in the APK and never sent anywhere else.

## Response

Success: HTTP 200, `Content-Type: image/jpeg`, the enhanced image as the body, plus:

    X-Elapsed-Ms: 4210
    X-Model: realesrgan-x4plus

Errors: any non-200, with a JSON body `{"error":"..."}`. The app treats every non-200 as a
failure and falls back; it does not parse error text.

## Limits the app will respect

- Upload: it sends the photo at up to 1600 px longest side, JPEG quality 90, so about 400 KB
  to 1.2 MB. It will not send the full 12 MP frame.
- Timeout: 120 s connect and read. After that the request is abandoned and the local path runs.
- One request per photo. No batching, no queue.

## Progress

Upload progress is known from bytes written. Server-side processing progress is not, so the
app shows an indeterminate stage ("السيرفر بيشتغل") between upload finished and the response.
If the backend can stream progress, it may send `X-Progress` headers on a chunked response
later; the app does not require it.

## Fallback, which is the important part

The cloud step is optional and never blocks a save:

1. No backend URL in settings → the app never calls it.
2. URL set but the request fails (timeout, non-200, bad image) → the app logs one line on the
   card and continues with the local pipeline. The photo is still saved.
3. The user's photo leaves the phone only when he taps the shutter with a backend configured,
   and the settings screen says so in one sentence.

## What the app does with the returned pixels

The returned image is used as a guide, not as the final photo: it is mixed into the local
pipeline result at a fixed strength, the same way the bundled model was, so the colour and
tone decisions stay local and the server only contributes detail. If the returned image's
size does not match the frame the app is working on, it is resized to match before mixing.

## Version

`/v1/` in the path. A breaking change gets `/v2/`, and the app keeps calling `/v1/` until it
is updated.
