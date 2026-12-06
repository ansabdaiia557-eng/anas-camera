# Where the real model could run, for free

Read from the vendors' own pages on 6 December 2026. Nothing here is built.

## 1. Hugging Face Spaces on ZeroGPU - the only genuinely free GPU

- https://huggingface.co/docs/hub/spaces-zerogpu
- https://huggingface.co/docs/hub/spaces-overview

Free personal accounts in good standing (verified email, older than 30 days) may host up to
2 Spaces on ZeroGPU. Creating an ordinary Gradio or Docker Space now requires a paid PRO plan;
this exception is what keeps it free.

Hardware: an NVIDIA RTX Pro 6000 Blackwell, half by default (48 GB VRAM). Real-ESRGAN runs in
seconds there. Usage is metered by a shared daily GPU-seconds quota; free accounts get the
smallest slice and PRO gets 8x plus queue priority. The free number is not published. Free
hardware Spaces sleep when unused, so the first request after a sleep pays a cold start.

Constraints: Gradio SDK only, GPU requested per call with a decorator, and a public Space puts
the photo on shared infrastructure.

## 2. His laptop - Quadro M1000M, 2 GB

Best quality per second, no quota, nothing leaves his house. 2 GB VRAM fits Real-ESRGAN in
tiles of about 192 px, which is the tiling the app already implements. Estimated from the
desktop measurement (128 px tile in 7.5 s on an 8-core CPU): a 1.2 MP photo is roughly 1-2
minutes, a 12 MP photo 15-20. Needs the laptop awake and reachable (Cloudflare Tunnel has a
free tier) plus a small server script. The app already falls back when a route is unavailable.

## 3. Oracle Cloud Always Free - real, but CPU only

- https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm

Ampere A1 is now 1,500 OCPU-hours and 9,000 GB-hours a month, i.e. 2 ARM cores and 12 GB
continuously (halved from 4/24 in June 2026). No GPU. Two ARM cores are roughly phone-class,
so a 12 MP frame is hours. Card verification required, and "out of host capacity" is common.

## 4. Colab and Kaggle - not servers

- https://research.google.com/colaboratory/faq.html
- https://www.kaggle.com/docs/efficient-gpu-usage

Colab: free, resources not guaranteed, VMs deleted when idle, and driving it as a backend for
another app is named as disallowed.
Kaggle: about 30 GPU-hours a week, free, no card, resets weekly. A notebook is not an endpoint
and there is no stable URL.

## 5. Free upscaling APIs

- https://freeapitools.dev/apis/image-upscaler/ - Real-ESRGAN 2x/4x, free tier 50 images/month
- https://deapi.ai/models/realesrgan-x4-upscale - playground

Demo-sized, and the photos go to an unknown third party.

## Recommendation sent to Anas

Laptop first (free, private, fastest), a ZeroGPU Space as the always-available fallback
(cold start, daily cap, shared infrastructure). Skip Oracle, Colab, Kaggle and the free APIs.

Every option uploads his photo somewhere that is not his phone, which is the opposite of the
on-device promise the app was built on. That trade is his to make, and the app must say where
the photo is going before it goes.
