ANAS CAMERA — AI MODEL

Live AI Zoom expects the general-photo Real-ESRGAN x4plus ncnn pair:
  realesrgan-x4plus.param
  realesrgan-x4plus.bin

Run tools/download_realesrgan_model.py from the project root to download the official
ncnn-format pair into this folder. The model uses ncnn input/output blobs named data/output.
Do not rename unrelated model files to these names. If the pair is missing, the app keeps
the camera usable and reports that the model is unavailable.
