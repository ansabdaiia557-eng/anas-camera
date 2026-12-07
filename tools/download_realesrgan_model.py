#!/usr/bin/env python3
"""Download the official ncnn Real-ESRGAN x4plus model pair into Android assets."""
from pathlib import Path
from urllib.request import Request, urlopen
import sys

ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / "app" / "src" / "main" / "assets" / "models"
FILES = {
    "realesrgan-x4plus.param": (
        "https://huggingface.co/edgetools/realesrgan/resolve/main/realesrgan-x4plus.param",
        50_000,
    ),
    "realesrgan-x4plus.bin": (
        "https://huggingface.co/edgetools/realesrgan/resolve/main/realesrgan-x4plus.bin",
        20_000_000,
    ),
}


def download(name: str, url: str, minimum: int) -> None:
    target = DEST / name
    if target.exists() and target.stat().st_size >= minimum:
        print(f"OK already present: {name} ({target.stat().st_size:,} bytes)")
        return
    tmp = target.with_suffix(target.suffix + ".part")
    print(f"Downloading {name} ...")
    req = Request(url, headers={"User-Agent": "AnasCamera-model-setup/1.0"})
    try:
        with urlopen(req, timeout=60) as response, tmp.open("wb") as out:
            while True:
                block = response.read(1024 * 1024)
                if not block:
                    break
                out.write(block)
        size = tmp.stat().st_size
        if size < minimum:
            raise RuntimeError(f"Downloaded file is too small ({size} bytes); expected at least {minimum}")
        tmp.replace(target)
        print(f"Saved {name} ({size:,} bytes)")
    except Exception:
        if tmp.exists():
            tmp.unlink()
        raise


def main() -> int:
    DEST.mkdir(parents=True, exist_ok=True)
    try:
        for name, (url, minimum) in FILES.items():
            download(name, url, minimum)
    except Exception as exc:
        print(f"Model download failed: {exc}", file=sys.stderr)
        return 1
    print("Model pair ready. Build the app; Live AI uses Real-ESRGAN x4plus.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
