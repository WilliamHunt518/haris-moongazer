#!/usr/bin/env python3
"""
Prepares the SARD detector demo (scenario SARD_Demo.json): real drone frames in View Scans, with boxes from a person
detector trained on this kind of footage. See docs/sard-demo.md.

The model and the images are not in this repository. Download them yourself into one folder (default: local-data/sard
in the repository root, git-ignored), unzipped; sub-folders are searched:

    sard_yolox_m_best.onnx    the detector (YOLOX-M fine-tuned on SARD)
    gss1.jpg ... gss2104.jpg  the SARD images, https://zenodo.org/records/24034563 (CC BY 4.0)

    pip install onnxruntime numpy pillow
    python tools/detect/sard_demo.py                      # or --data D:/somewhere/sard

Writes server/web/images/SARD/ (git-ignored): a sharp and a compressed version of each scan, and detections.json.
Runs offline; the browser and the HARIS server never run the model.
"""
import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MODEL = "sard_yolox_m_best.onnx"
CROP = (1280, 720)          # size of a scan, cut from the 1920 x 1080 frame
LOW = (384, 216)            # size of the compressed version
NET_W, NET_H = 1280, 736    # model input


def find(data, name):
    return next(iter(sorted(data.rglob(name))), None) if data.is_dir() else None


def detect(sess, img, conf, iou=0.45):
    """People in a whole frame as [x1, y1, x2, y2, score] in its pixels, best first."""
    import numpy as np
    from PIL import Image
    r = min(NET_W / img.width, NET_H / img.height)
    w, h = round(img.width * r), round(img.height * r)
    x = np.full((NET_H, NET_W, 3), 114, np.float32)     # padded at the right and bottom, 0-255, BGR: as in training
    x[:h, :w] = np.asarray(img.resize((w, h), Image.BILINEAR))[:, :, ::-1]
    out = sess.run(None, {sess.get_inputs()[0].name: x.transpose(2, 0, 1)[None]})[0][0]   # cx, cy, w, h, obj, person
    score = out[:, 4] * out[:, 5]
    out, score = out[score >= conf], score[score >= conf]
    b = np.concatenate([out[:, :2] - out[:, 2:4] / 2, out[:, :2] + out[:, 2:4] / 2], 1) / r
    order, keep = list(score.argsort()[::-1]), []
    while order:
        i = order.pop(0)
        keep.append([*map(float, b[i]), float(score[i])])
        rest = []
        for j in order:
            iw = min(b[i, 2], b[j, 2]) - max(b[i, 0], b[j, 0])
            ih = min(b[i, 3], b[j, 3]) - max(b[i, 1], b[j, 1])
            inter = max(iw, 0) * max(ih, 0)
            area = lambda q: (q[2] - q[0]) * (q[3] - q[1])
            if inter / (area(b[i]) + area(b[j]) - inter + 1e-9) < iou:
                rest.append(j)
        order = rest
    return keep


def in_crop(boxes, x0, y0, size=CROP):
    """Frame boxes as viewer detections for a crop: those centred in it, clipped, as fractions of it."""
    W, H = size
    out = []
    for x1, y1, x2, y2, s in boxes:
        if not (x0 <= (x1 + x2) / 2 < x0 + W and y0 <= (y1 + y2) / 2 < y0 + H):
            continue
        x1, y1, x2, y2 = max(x1 - x0, 0), max(y1 - y0, 0), min(x2 - x0, W), min(y2 - y0, H)
        out.append({"label": "person", "score": round(s, 3),
                    "box": [round(x1 / W, 4), round(y1 / H, 4), round((x2 - x1) / W, 4), round((y2 - y1) / H, 4)]})
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--data", type=Path, default=ROOT / "local-data" / "sard", help="folder with the model and the images")
    ap.add_argument("--out", type=Path, default=ROOT / "server" / "web" / "images" / "SARD")
    ap.add_argument("--conf", type=float, default=0.3, help="minimum score")
    a = ap.parse_args()

    frames = json.loads((Path(__file__).parent / "sard_demo_frames.json").read_text(encoding="utf-8"))["scans"]
    model, first = find(a.data, MODEL), find(a.data, frames[0]["frame"] + ".jpg")
    missing = []
    if not model:
        missing.append(f"  {MODEL}: the trained detector (docs/sard-demo.md says where to get it)")
    if not first:
        missing.append("  the SARD images: unzip SARD-fixed.zip from https://zenodo.org/records/24034563 (4.8 GB)")
    if missing:
        sys.exit(f"Not found under {a.data}:\n" + "\n".join(missing) + "\nPut them there, or pass --data <folder>.")
    absent = [f["frame"] for f in frames if not (first.parent / (f["frame"] + ".jpg")).exists()]
    if absent:
        sys.exit(f"Images missing from {first.parent}: {', '.join(absent)}")
    try:
        import onnxruntime as ort
        from PIL import Image
    except ImportError as e:
        sys.exit(f"{e}. Run: pip install onnxruntime numpy pillow")

    sess = ort.InferenceSession(str(model), providers=["CPUExecutionProvider"])
    a.out.mkdir(parents=True, exist_ok=True)
    result = {"_about": {"model": MODEL, "conf": a.conf, "images": "SARD, Sambolek and Ivasic-Kos, CC BY 4.0, cropped",
                         "box": "[x, y, w, h], top-left corner and size as fractions of the image"}}
    for f in frames:
        img = Image.open(first.parent / (f["frame"] + ".jpg")).convert("RGB")
        x0, y0 = f["crop"]
        dets = in_crop(detect(sess, img, a.conf), x0, y0)
        scan = img.crop((x0, y0, x0 + CROP[0], y0 + CROP[1]))
        scan.save(a.out / f"{f['scan']}-high.jpg", quality=92)
        scan.resize(LOW, Image.BILINEAR).save(a.out / f"{f['scan']}-low.jpg", quality=40)
        # The drone runs the detector on its full frame, so the compressed scan carries the same boxes
        for res in ("high", "low"):
            result[f"SARD/{f['scan']}-{res}.jpg"] = dets
        print(f"{f['scan']}  {f['frame']}  {len(dets)} detected")
    # Written last: HARIS takes this file as the sign that the demo is ready
    (a.out / "detections.json").write_text(json.dumps(result, indent=1), encoding="utf-8")
    print(f"Wrote {a.out}\nNow start HARIS and launch Resolution study, variant 'Trained detector on real drone frames'.")


if __name__ == "__main__":
    main()
