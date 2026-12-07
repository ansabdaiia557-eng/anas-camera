#!/usr/bin/env python3
"""Static setup checks for the V40 Live AI Zoom source and downloaded model files."""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/com/anas/camera/MainActivity.kt"
MODEL_DIR = ROOT / "app/src/main/assets/models"
source = MAIN.read_text(encoding="utf-8")
checks = {
    "software zoom cap is 10x": "private fun maxZoom(): Float = 10f" in source,
    "software crop is applied to PreviewView": "previewView.scaleX = softwareExtra" in source and "previewView.scaleY = softwareExtra" in source,
    "live AI selects Real-ESRGAN x4plus": 'it.id == "realesrgan-x4plus"' in source,
    "live inference timing is reported": "inferenceMs" in source and "SrEngine.gpu()" in source,
}
for label, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " - " + label)

param = MODEL_DIR / "realesrgan-x4plus.param"
weights = MODEL_DIR / "realesrgan-x4plus.bin"
model_ready = param.exists() and param.stat().st_size > 50_000 and weights.exists() and weights.stat().st_size > 20_000_000
print(("PASS" if model_ready else "WAIT") + " - Real-ESRGAN model pair " + ("present" if model_ready else "not downloaded yet"))
if not all(checks.values()):
    sys.exit(1)
if not model_ready:
    print("Run: python tools/download_realesrgan_model.py")
