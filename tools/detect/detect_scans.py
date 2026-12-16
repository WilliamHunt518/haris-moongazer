#!/usr/bin/env python3
"""
Proof of concept: run a YOLO object detector over the scan images and write server/web/images/detections.json,
which the Modern-look View Scans viewer draws as boxes (see docs/architecture.md#sensor-viewer).

Runs offline, before a study or demo, so the browser never runs a model. Uses ONNX Runtime and the COCO-trained
YOLOv5 ONNX exports from the ultralytics/yolov5 v7.0 release (no PyTorch needed):

    python -m venv .venv && .venv/bin/pip install onnxruntime numpy pillow
    curl -L -o yolov5m.onnx https://github.com/ultralytics/yolov5/releases/download/v7.0/yolov5m.onnx
    .venv/bin/python tools/detect/detect_scans.py --model yolov5m.onnx

Scan images are large aerial views with small people in them, so by default each image is also cut into overlapping
tiles at its native resolution (as SAHI does) and the tile results are merged with the whole-image pass.
Low-resolution scans get exactly one box each, labelled "possible casualty" with no score: the story is that the
drone's own detector looked at its full-resolution frame, flagged something, and sent a compressed image. So the box is
the single best person candidate in the matching high-resolution image (same framing, file name with Low -> High),
at any confidence. Empty scenes get a box too (on whatever looks most like a person), so the box alone does not give
the answer away. Use --no-onboard to detect on the low-resolution files themselves instead.

COCO models are trained on street-level photos, so expect misses and false alarms on top-down imagery: a model
fine-tuned on aerial data (for example VisDrone) is the next step, and exports to ONNX the same way.
"""
import argparse
import json
import os
import sys

import numpy as np
from PIL import Image
import onnxruntime as ort

COCO = ["person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat", "traffic light",
        "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat", "dog", "horse", "sheep", "cow",
        "elephant", "bear", "zebra", "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
        "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard",
        "tennis racket", "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
        "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
        "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse", "remote", "keyboard", "cell phone",
        "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase", "scissors", "teddy bear",
        "hair drier", "toothbrush"]


def letterbox(img, size):
    """Resize keeping aspect ratio and pad to size x size. Returns the array and the scale and padding used."""
    w, h = img.size
    r = min(size / w, size / h)
    nw, nh = int(round(w * r)), int(round(h * r))
    canvas = Image.new("RGB", (size, size), (114, 114, 114))
    px, py = (size - nw) // 2, (size - nh) // 2
    canvas.paste(img.resize((nw, nh), Image.BILINEAR), (px, py))
    x = np.asarray(canvas, dtype=np.float32).transpose(2, 0, 1)[None] / 255.0
    return x, r, px, py


def run(sess, img, size, conf):
    """One forward pass. Returns [x1, y1, x2, y2, score, cls] in the given image's pixels."""
    x, r, px, py = letterbox(img, size)
    inp = sess.get_inputs()[0]
    if inp.type == "tensor(float16)":   # some release exports are half precision
        x = x.astype(np.float16)
    out = sess.run(None, {inp.name: x})[0][0].astype(np.float32)   # (N, 85): cx, cy, w, h, obj, 80 class scores
    cls = out[:, 5:].argmax(1)
    score = out[:, 4] * out[np.arange(len(out)), 5 + cls]
    keep = score >= conf
    out, cls, score = out[keep], cls[keep], score[keep]
    cx, cy, bw, bh = [(out[:, i] - (px if i == 0 else py if i == 1 else 0)) / r for i in range(4)]
    return np.stack([cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2, score, cls], 1)


def nms(d, iou=0.45):
    """Class-wise non-maximum suppression."""
    if not len(d):
        return d
    keep = []
    for c in np.unique(d[:, 5]):
        b = d[d[:, 5] == c]
        b = b[b[:, 4].argsort()[::-1]]
        while len(b):
            keep.append(b[0])
            if len(b) == 1:
                break
            xx1 = np.maximum(b[0, 0], b[1:, 0]); yy1 = np.maximum(b[0, 1], b[1:, 1])
            xx2 = np.minimum(b[0, 2], b[1:, 2]); yy2 = np.minimum(b[0, 3], b[1:, 3])
            inter = np.clip(xx2 - xx1, 0, None) * np.clip(yy2 - yy1, 0, None)
            area = lambda q: (q[..., 2] - q[..., 0]) * (q[..., 3] - q[..., 1])
            # Also drop boxes mostly inside a better one: whole-image and tile passes see the same person at two scales
            b = b[1:][(inter / (area(b[0]) + area(b[1:]) - inter + 1e-9) < iou) &
                      (inter / (np.minimum(area(b[0]), area(b[1:])) + 1e-9) < 0.6)]
    return np.array(keep)


def detect(sess, img, size, conf, tile):
    W, H = img.size
    dets = [run(sess, img, size, conf)]
    if tile and max(W, H) > tile * 1.25:
        step = int(tile * 0.75)
        for y0 in list(range(0, max(H - tile, 0), step)) + [max(H - tile, 0)]:
            for x0 in list(range(0, max(W - tile, 0), step)) + [max(W - tile, 0)]:
                d = run(sess, img.crop((x0, y0, x0 + tile, y0 + tile)), size, conf)
                d[:, [0, 2]] += x0; d[:, [1, 3]] += y0
                dets.append(d)
    return nms(np.concatenate(dets))


def high_res_pair(path):
    """The high-resolution file showing the same scene as a low-resolution one, or None."""
    d, f = os.path.split(path)
    if "Low" not in f:
        return None
    p = os.path.join(d.replace("Low Res", "High Res"), f.replace("Low", "High"))
    return p if p != path and os.path.exists(p) else None


def onboard_box(sess, high_path, a, keep):
    """One 'possible casualty' box: the best candidate in the high-res pair, at any confidence, without a score."""
    img = Image.open(high_path).convert("RGB")
    W, H = img.size
    d = detect(sess, img, a.size, 0.001, a.tile)
    if keep is not None and len(d) and np.isin(d[:, 5], list(keep)).any():
        d = d[np.isin(d[:, 5], list(keep))]
    if not len(d):
        return []
    x1, y1, x2, y2 = d[d[:, 4].argmax(), :4]
    x1, y1, x2, y2 = max(0, x1), max(0, y1), min(W, x2), min(H, y2)
    # A little margin, so the box frames the spot rather than outlining a shape
    mx, my = (x2 - x1) * 0.15, (y2 - y1) * 0.15
    x1, y1, x2, y2 = x1 - mx, y1 - my, x2 + mx, y2 + my
    # At least about person-sized, so a tiny box on an empty scene does not stand out from a real find
    cx, cy = (x1 + x2) / 2, (y1 + y2) / 2
    bw, bh = max(x2 - x1, 0.045 * W), max(y2 - y1, 0.075 * H)
    x1, y1, x2, y2 = max(0, cx - bw / 2), max(0, cy - bh / 2), min(W, cx + bw / 2), min(H, cy + bh / 2)
    return [{"label": "possible casualty", "score": None, "simulated": True,
             "box": [round(x1 / W, 4), round(y1 / H, 4), round((x2 - x1) / W, 4), round((y2 - y1) / H, 4)]}]


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--model", required=True, help="YOLOv5 ONNX file (COCO, 640 input)")
    ap.add_argument("--images", default=os.path.join(here, "..", "..", "server", "web", "images"))
    ap.add_argument("--out", default=None, help="default: <images>/detections.json")
    ap.add_argument("--conf", type=float, default=0.25, help="minimum score")
    ap.add_argument("--classes", default="person", help="comma-separated COCO names to keep, or 'all'")
    ap.add_argument("--size", type=int, default=640, help="model input size")
    ap.add_argument("--upscale", type=int, default=1920,
                    help="enlarge narrower images to this width before detecting (small objects in low-res scans); 0 = off")
    ap.add_argument("--no-onboard", dest="onboard", action="store_false",
                    help="detect on low-res files directly instead of one 'possible casualty' box from the high-res pair")
    ap.add_argument("--tile", type=int, default=640, help="tile size in image pixels for small objects; 0 = off")
    a = ap.parse_args()

    keep = None if a.classes == "all" else {COCO.index(c.strip()) for c in a.classes.split(",")}
    sess = ort.InferenceSession(a.model, providers=["CPUExecutionProvider"])
    root = os.path.abspath(a.images)
    result = {}
    for dirpath, _, files in sorted(os.walk(root)):
        for f in sorted(files):
            if not f.lower().endswith((".png", ".jpg", ".jpeg")):
                continue
            path = os.path.join(dirpath, f)
            rel = os.path.relpath(path, root).replace(os.sep, "/")
            pair = high_res_pair(path)
            if a.onboard and pair:
                result[rel] = onboard_box(sess, pair, a, keep)
                print(f"  1* {rel}", file=sys.stderr)
                continue
            img = Image.open(path).convert("RGB")
            W, H = img.size
            k = a.upscale / W if a.upscale and W < a.upscale else 1.0
            work = img.resize((round(W * k), round(H * k)), Image.BICUBIC) if k > 1 else img
            d = detect(sess, work, a.size, a.conf, a.tile)
            if len(d):
                d[:, :4] /= k
            items = []
            for x1, y1, x2, y2, s, c in (d if len(d) else []):
                if keep is not None and int(c) not in keep:
                    continue
                x1, y1, x2, y2 = max(0, x1), max(0, y1), min(W, x2), min(H, y2)
                items.append({"label": COCO[int(c)], "score": round(float(s), 3),
                              "box": [round(x1 / W, 4), round(y1 / H, 4), round((x2 - x1) / W, 4), round((y2 - y1) / H, 4)]})
            items.sort(key=lambda q: -q["score"])
            result[rel] = items
            print(f"{len(items):3d}  {rel}", file=sys.stderr)
    out = a.out or os.path.join(root, "detections.json")
    with open(out, "w") as fh:
        json.dump({"_about": {"model": os.path.basename(a.model), "conf": a.conf, "classes": a.classes, "tile": a.tile,
                              "box": "[x, y, w, h], top-left corner and size as fractions of the image"}} | result, fh, indent=1)
    print("wrote", out, file=sys.stderr)


if __name__ == "__main__":
    main()
