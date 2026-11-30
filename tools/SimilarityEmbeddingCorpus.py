#!/usr/bin/env python3
"""Optional host-only benchmark input builder, never part of the Android app.

Use the checksum-pinned MobileNet model from app/build.gradle.kts, and a
local directory of nonprivate/public photographic test images. Input
normalization (mean 0, std 255) comes from that model's TFLITE_METADATA.
PIL/LiteRT reproduce bounded decoding and RGB preprocessing approximately;
this is NOT device/runtime evidence.
"""
import argparse
import hashlib
import time
from pathlib import Path
from io import BytesIO

import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageOps
from ai_edge_litert.interpreter import Interpreter

MODEL_SHA = "bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40"


def variants(original):
    w, h = original.size
    # jpeg roundtrip is saved in the decoded form to keep the benchmark
    # inputs identical for the Python inference and Java fingerprint steps.
    def jpeg(image, quality):
        data = BytesIO()
        image.save(data, "JPEG", quality=quality)
        data.seek(0)
        return Image.open(data).convert("RGB")

    yield "original", original
    yield "jpeg85", jpeg(original, 85)
    yield "small45", jpeg(original.resize((w // 2, h // 2), Image.Resampling.LANCZOS), 45)
    yield "crop", original.crop((round(w * .09), round(h * .09),
                                 round(w * .91), round(h * .91)))
    # Shift content without a wraparound seam.
    shifted = Image.new("RGB", (w, h), (15, 15, 15))
    shifted.paste(original, (round(w * .035), round(h * .03)))
    yield "shift", shifted
    yield "rotate4", original.rotate(4, Image.Resampling.BICUBIC)
    yield "brightness", ImageEnhance.Brightness(original).enhance(1.15)
    edit = original.copy()
    d = ImageDraw.Draw(edit)
    d.ellipse((round(w * .42), round(h * .42), round(w * .55), round(h * .55)),
              fill=(210, 80, 45))
    yield "local-edit", edit
    yield "rotate90", original.transpose(Image.Transpose.ROTATE_90)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("model", type=Path)
    p.add_argument("photos", type=Path)
    p.add_argument("out", type=Path)
    a = p.parse_args()
    assert hashlib.sha256(a.model.read_bytes()).hexdigest() == MODEL_SHA
    a.out.mkdir(parents=True, exist_ok=True)
    interpreter = Interpreter(model_path=str(a.model), num_threads=2)
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]
    out = interpreter.get_output_details()[0]
    assert tuple(inp["shape"]) == (1, 224, 224, 3)
    assert tuple(out["shape"]) == (1, 1024)
    records = []
    elapsed = 0
    for path in sorted(a.photos.iterdir()):
        if path.suffix.lower() not in (".jpg", ".jpeg", ".png"):
            continue
        # graf1/graf3 are distinct views of the same scene; retain that
        # deliberately as a real same-scene example rather than a copy.
        pairs = {"graf1": "graf", "graf3": "graf", "leuvenA": "leuven", "leuvenB": "leuven",
                 "aero1": "aero", "aero3": "aero", "aloeL": "aloe", "aloeR": "aloe",
                 "rubberwhale1": "rubberwhale", "rubberwhale2": "rubberwhale",
                 "basketball1": "basketball", "basketball2": "basketball",
                 "motorcycle_left": "motorcycle", "motorcycle_right": "motorcycle"}
        label = pairs.get(path.stem, path.stem)
        original = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
        print(f"source {path.name} sha256={hashlib.sha256(path.read_bytes()).hexdigest()}")
        for kind, image in variants(original):
            stem = f"{path.stem}-{kind}"
            image_path = a.out / f"{stem}.png"
            image.save(image_path)
            start = time.perf_counter()
            bound = image.copy()
            bound.thumbnail((224, 224), Image.Resampling.BILINEAR)
            pixels = np.asarray(bound.resize((224, 224), Image.Resampling.BILINEAR),
                                dtype=np.float32) / 255
            interpreter.set_tensor(inp["index"], pixels[None])
            interpreter.invoke()
            v = interpreter.get_tensor(out["index"])[0]
            v = np.floor(v.astype(np.float64) / np.linalg.norm(v.astype(np.float64)) *
                         127 + .5).clip(-127, 127).astype(np.int8)
            elapsed += time.perf_counter() - start
            vector_path = a.out / f"{stem}.bin"
            vector_path.write_bytes(v.tobytes())
            records.append((label, kind, image_path.name, vector_path.name))
    (a.out / "manifest.tsv").write_text("".join("\t".join(r) + "\n" for r in records))
    print(f"MODEL_INPUTS={len(records)} host_preprocess_and_inference_ms={elapsed*1000:.1f}")


if __name__ == "__main__":
    main()
