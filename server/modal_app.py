"""Real-ESRGAN as an HTTP endpoint on Modal (free Starter credits, no card).

Deploy:  modal deploy server/modal_app.py
The app posts a JPEG and gets a PNG back. Pixels in, bigger pixels out: no prompt anywhere.
"""
import modal

image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install("libgl1", "libglib2.0-0")
    .pip_install("torch", "torchvision", "numpy", "opencv-python-headless",
                 "basicsr", "realesrgan", "fastapi[standard]", "pillow")
)

app = modal.App("anas-upscale", image=image)
weights = modal.Volume.from_name("anas-upscale-weights", create_if_missing=True)

MODELS = {
    "x4plus": ("https://github.com/xinntao/Real-ESRGAN/releases/download/v0.1.0/RealESRGAN_x4plus.pth", 23),
    "general-x4v3": ("https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-x4v3.pth", 23),
}


@app.cls(gpu="T4", timeout=300, container_idle_timeout=120, volumes={"/w": weights})
class Upscaler:
    @modal.enter()
    def load(self):
        import torch
        from basicsr.archs.rrdbnet_arch import RRDBNet
        from realesrgan import RealESRGANer
        self.ups = {}
        for name, (url, blocks) in MODELS.items():
            model = RRDBNet(num_in_ch=3, num_out_ch=3, num_feat=64, num_block=blocks,
                            num_grow_ch=32, scale=4)
            self.ups[name] = RealESRGANer(scale=4, model_path=url, model=model, tile=0,
                                          tile_pad=10, pre_pad=0, half=True,
                                          device=torch.device("cuda"))

    @modal.fastapi_endpoint(method="POST", docs=True)
    def upscale(self, body: bytes, scale: float = 4.0, model: str = "x4plus"):
        import cv2
        import numpy as np
        from fastapi import Response
        img = cv2.imdecode(np.frombuffer(body, np.uint8), cv2.IMREAD_COLOR)
        if img is None:
            return Response(content=b"not an image", status_code=400)
        out, _ = self.ups.get(model, self.ups["x4plus"]).enhance(img, outscale=float(scale))
        ok, buf = cv2.imencode(".png", out)
        return Response(content=buf.tobytes(), media_type="image/png")
