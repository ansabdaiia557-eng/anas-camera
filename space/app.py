"""Real-ESRGAN on Hugging Face ZeroGPU, for the Anas Camera app.

One job: take an image, return it upscaled. No prompt, no model choosing parameters.
"""
import os
import numpy as np
import cv2
import torch
import gradio as gr
import spaces

# basicsr 1.4.2 imports a module that newer torchvision removed; the shim keeps it importable
try:
    import torchvision.transforms.functional_tensor  # noqa: F401
except Exception:
    import sys
    import types
    import torchvision.transforms.functional as _F
    shim = types.ModuleType("torchvision.transforms.functional_tensor")
    shim.rgb_to_grayscale = _F.rgb_to_grayscale
    sys.modules["torchvision.transforms.functional_tensor"] = shim

from basicsr.archs.rrdbnet_arch import RRDBNet
from realesrgan import RealESRGANer

MODELS = {
    "RealESRGAN_x4plus": ("https://github.com/xinntao/Real-ESRGAN/releases/download/v0.1.0/RealESRGAN_x4plus.pth", 4, 23),
    "realesr-general-x4v3": ("https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-x4v3.pth", 4, 23),
}

_cache = {}


def get_upsampler(name, scale):
    key = (name, scale)
    if key in _cache:
        return _cache[key]
    url, native, blocks = MODELS.get(name, MODELS["RealESRGAN_x4plus"])
    model = RRDBNet(num_in_ch=3, num_out_ch=3, num_feat=64, num_block=blocks, num_grow_ch=32, scale=4)
    up = RealESRGANer(
        scale=4,
        model_path=url,
        model=model,
        tile=0,
        tile_pad=10,
        pre_pad=0,
        half=True,
        device=torch.device("cuda"),
    )
    _cache[key] = up
    return up


@spaces.GPU(duration=90)
def upscale(image, scale=4, model_name="RealESRGAN_x4plus", denoise=0.5):
    if image is None:
        raise gr.Error("no image")
    img = np.array(image)
    if img.ndim == 2:
        img = cv2.cvtColor(img, cv2.COLOR_GRAY2BGR)
    else:
        img = cv2.cvtColor(img, cv2.COLOR_RGB2BGR)
    up = get_upsampler(model_name, scale)
    if model_name == "realesr-general-x4v3" and denoise is not None:
        up.model.load_state_dict(
            torch.load(MODELS[model_name][0], map_location="cpu"), strict=True
        )
    out, _ = up.enhance(img, outscale=float(scale))
    return cv2.cvtColor(out, cv2.COLOR_BGR2RGB)


demo = gr.Interface(
    fn=upscale,
    inputs=[
        gr.Image(type="pil", label="photo"),
        gr.Slider(1, 4, value=4, step=1, label="scale"),
        gr.Dropdown(list(MODELS.keys()), value="RealESRGAN_x4plus", label="model"),
        gr.Slider(0, 1, value=0.5, label="denoise (general model only)"),
    ],
    outputs=gr.Image(type="pil", label="upscaled"),
    title="Anas Upscale",
    description="Real-ESRGAN. Upload one photo, get it back larger.",
)

if __name__ == "__main__":
    demo.launch()
