#!/usr/bin/env python3
"""
Builds the image folder for the SARD demo scenario (web/scenarios/SARD_Demo.json): real aerial frames of actors
playing missing and injured people, with boxes from a YOLOX person detector.

The frames and the model are NOT in the repository (the dataset is 4.8 GB, the model about 100 MB). Download them
once, run this script, and point the server at the folder it writes:

  1. SARD (Sambolek and Ivasic-Kos, University of Rijeka, CC BY 4.0): https://zenodo.org/records/24034563
     Unzip anywhere. The script finds every Pascal VOC .xml file below --sard (the fog/snow/blur copies in "Corr"
     folders are skipped).
  2. A YOLOX ONNX model. The SARD fine-tuned one (person only) is in the release sard-yolox-m-v1 of Will's private
     familiar-atak repo; the stock COCO ones work too, worse:
     https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_m.onnx (they find few people:
     SARD people are 45-70 px and these run at 640 px).
  3. pip install onnxruntime numpy pillow   (onnxruntime-gpu also works)
     python tools/detect/prepare_sard.py --sard D:/SARD --model sard_yolox_m.onnx --eval-list splits.json
  4. Start the server with HARIS_SARD_DIR=<the --out folder>. Without it the server looks in ../datasets/SARD/haris
     (relative to server/), which is where --out goes by default when run from the repository root.

What it writes to --out (served at images/sard/):
  scanNN_high.jpg   the full 1920 x 1080 frame
  scanNN_low.jpg    the same frame at 384 x 216, like the original study's low-resolution scans
  detections.json   boxes for the sensor viewer, keyed "sard/scanNN_high.jpg" etc. (see app/views/sensorViewer.js)
and, next to the folder (NOT served, because it gives the answers away): <out>_frames.csv, which SARD frame each
scan is, and whether it is a casualty.

Which frame fills which scan: the scenario's targets are read in order; a target with "real": true gets a frame with
someone lying or sitting on the ground, "real": false a frame with nobody down (only people standing or walking, or no
one). Frames come from --eval-list when given (use the held-out validation and test scenes, so the model has not seen
them in training), spread out so no two are neighbouring video frames. --seed makes the choice repeatable.

Boxes: the high-resolution scan shows the model's detections with their scores. The low-resolution scan shows the
same boxes without scores and labelled "possible person", as if the drone's onboard detector ran on its full frame
and sent a compressed picture with the boxes: a score could give the answer away before anyone looks. Every
low-resolution scan gets at least one box (the best candidate at any score), as the scenario's story is that the drone
flagged something.
"""
import argparse
import csv
import json
import os
import random
import re
import sys
import xml.etree.ElementTree as ET

import numpy as np
from PIL import Image

LYING = {"laying_down", "lying", "lying_down", "laying"}
SITTING = {"seated", "sitting", "sit"}
LOW_SIZE = (384, 216)


# ---------------------------------------------------------------------------------------------------------------
# Dataset

def find_frames(root):
    """Every annotated frame below root: {stem: {"xml", "image", "poses": [..], "boxes": [..], "w", "h"}}."""
    frames = {}
    images = {}
    for d, dirs, files in os.walk(root):
        dirs[:] = [x for x in dirs if "corr" not in x.lower()]
        for f in files:
            stem, ext = os.path.splitext(f)
            if ext.lower() in (".jpg", ".jpeg", ".png"):
                images.setdefault(stem, os.path.join(d, f))
    for d, dirs, files in os.walk(root):
        dirs[:] = [x for x in dirs if "corr" not in x.lower()]
        for f in files:
            if not f.lower().endswith(".xml"):
                continue
            try:
                t = ET.parse(os.path.join(d, f)).getroot()
            except ET.ParseError:
                continue
            if t.tag != "annotation":
                continue
            name = (t.findtext("filename") or f).strip()
            stem = os.path.splitext(name)[0]
            img = images.get(stem) or images.get(os.path.splitext(f)[0])
            if not img:
                continue
            poses, boxes = [], []
            for o in t.findall("object"):
                poses.append((o.findtext("name") or "").strip().lower())
                b = o.find("bndbox")
                if b is not None:
                    boxes.append([float(b.findtext(k)) for k in ("xmin", "ymin", "xmax", "ymax")])
            size = t.find("size")
            w = int(float(size.findtext("width"))) if size is not None else 0
            h = int(float(size.findtext("height"))) if size is not None else 0
            frames[os.path.splitext(os.path.basename(img))[0]] = {
                "xml": os.path.join(d, f), "image": img, "poses": poses, "boxes": boxes, "w": w, "h": h}
    return frames


def is_down(frame):
    return any(p in LYING or p in SITTING for p in frame["poses"])


def lying_count(frame):
    return sum(p in LYING for p in frame["poses"])


def stems_in(path, known):
    """Frame names mentioned anywhere in a split file (JSON, CSV or plain text), in the order they appear."""
    text = open(path, encoding="utf-8", errors="replace").read()
    seen, out = set(), []
    for tok in re.findall(r"[A-Za-z0-9_\-]+", text):
        if tok in known and tok not in seen:
            seen.add(tok)
            out.append(tok)
    return out


def frame_number(stem):
    m = re.search(r"(\d+)$", stem)
    return (re.sub(r"\d+$", "", stem), int(m.group(1))) if m else (stem, 0)


def pick(frames, pool, want_down, n, rng, taken, gap):
    """n frames from pool, casualty or not, at least `gap` frame numbers away from every frame already taken."""
    cands = [s for s in pool if is_down(frames[s]) == want_down]
    if want_down:   # lying people first: they are the casualties the dataset is about
        rng.shuffle(cands)
        cands.sort(key=lambda s: -min(lying_count(frames[s]), 1))
    else:
        rng.shuffle(cands)
    out = []
    for s in cands:
        if len(out) == n:
            break
        prefix, num = frame_number(s)
        if any(p == prefix and abs(num - q) < gap for p, q in taken):
            continue
        taken.append((prefix, num))
        out.append(s)
    return out


# ---------------------------------------------------------------------------------------------------------------
# YOLOX via ONNX Runtime

class Yolox:
    def __init__(self, path, legacy=False, person_class=0, decoded=None):
        import onnxruntime as ort
        prov = [p for p in ("CUDAExecutionProvider", "CPUExecutionProvider") if p in ort.get_available_providers()]
        self.sess = ort.InferenceSession(path, providers=prov)
        inp = self.sess.get_inputs()[0]
        self.name, self.half = inp.name, inp.type == "tensor(float16)"
        self.h, self.w = int(inp.shape[2]), int(inp.shape[3])
        self.legacy, self.person, self.decoded = legacy, person_class, decoded

    def _grid_decode(self, out):
        grids, strides = [], []
        for s in (8, 16, 32):
            hs, ws = self.h // s, self.w // s
            xv, yv = np.meshgrid(np.arange(ws), np.arange(hs))
            grids.append(np.stack((xv, yv), 2).reshape(-1, 2))
            strides.append(np.full((hs * ws, 1), s))
        g, st = np.concatenate(grids), np.concatenate(strides)
        out = out.copy()
        out[:, :2] = (out[:, :2] + g) * st
        out[:, 2:4] = np.exp(out[:, 2:4]) * st
        return out

    def detect(self, img, conf):
        """[(x1, y1, x2, y2, score)] in img pixels, person class only, after NMS."""
        iw, ih = img.size
        r = min(self.w / iw, self.h / ih)
        nw, nh = int(round(iw * r)), int(round(ih * r))
        canvas = Image.new("RGB", (self.w, self.h), (114, 114, 114))
        canvas.paste(img.convert("RGB").resize((nw, nh), Image.BILINEAR), (0, 0))   # YOLOX pads bottom-right
        x = np.asarray(canvas, dtype=np.float32)
        if self.legacy:   # YOLOX 0.1.x exports: RGB, 0..1, ImageNet mean and std
            x = (x / 255.0 - [0.485, 0.456, 0.406]) / [0.229, 0.224, 0.225]
        else:             # YOLOX 0.2+ (and models trained with it): BGR, 0..255
            x = x[..., ::-1]
        x = np.ascontiguousarray(x.transpose(2, 0, 1)[None], dtype=np.float16 if self.half else np.float32)
        out = self.sess.run(None, {self.name: x})[0][0].astype(np.float32)
        decoded = self.decoded if self.decoded is not None else float(np.max(out[:, 2])) > 20
        if not decoded:
            out = self._grid_decode(out)
        scores = out[:, 4] * out[:, 5 + self.person]
        keep = scores >= conf if conf > 0 else scores == scores.max()   # conf 0: the single best candidate
        b, s = out[keep, :4], scores[keep]
        boxes = np.stack([b[:, 0] - b[:, 2] / 2, b[:, 1] - b[:, 3] / 2, b[:, 0] + b[:, 2] / 2, b[:, 1] + b[:, 3] / 2], 1) / r
        boxes[:, [0, 2]] = boxes[:, [0, 2]].clip(0, iw)
        boxes[:, [1, 3]] = boxes[:, [1, 3]].clip(0, ih)
        return [tuple(boxes[i]) + (float(s[i]),) for i in nms(boxes, s, 0.45)]


def nms(boxes, scores, iou):
    order, keep = list(np.argsort(-scores)), []
    while order:
        i = order.pop(0)
        keep.append(i)
        order = [j for j in order if box_iou(boxes[i], boxes[j]) < iou]
    return keep


def box_iou(a, b):
    ix = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    iy = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return inter / union if union > 0 else 0.0


def norm(b, w, h):
    b = [float(v) for v in b[:4]]
    return [round(b[0] / w, 4), round(b[1] / h, 4), round((b[2] - b[0]) / w, 4), round((b[3] - b[1]) / h, 4)]


# ---------------------------------------------------------------------------------------------------------------

def main():
    here = os.path.dirname(os.path.abspath(__file__))
    repo = os.path.abspath(os.path.join(here, "..", ".."))
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--sard", required=True, help="folder the SARD zip was unpacked into")
    ap.add_argument("--model", required=True, help="YOLOX .onnx file")
    ap.add_argument("--out", default=os.path.join(repo, "datasets", "SARD", "haris"),
                    help="folder to write (default: datasets/SARD/haris in the repository, where the server looks)")
    ap.add_argument("--scenario", default=os.path.join(repo, "server", "web", "scenarios", "SARD_Demo.json"))
    ap.add_argument("--eval-list", help="file naming the held-out frames to choose from (any format); default: all")
    ap.add_argument("--conf", type=float, default=0.3, help="score cut-off for boxes (default 0.3)")
    ap.add_argument("--legacy", action="store_true", help="input normalised with ImageNet mean/std, RGB (very old exports; the releases above do not need it)")
    ap.add_argument("--decoded", choices=["auto", "yes", "no"], default="auto",
                    help="whether the ONNX output is already decoded to pixels (default: guess)")
    ap.add_argument("--gap", type=int, default=30, help="minimum frame-number gap between chosen frames")
    ap.add_argument("--seed", type=int, default=7)
    a = ap.parse_args()

    scen = json.load(open(a.scenario, encoding="utf-8"))
    slots = []
    for t in scen.get("targets", []):
        hr = (t.get("highRes") or "").strip()
        m = re.match(r"sard/(scan\d+)_high\.jpg$", hr)
        if m:
            slots.append((m.group(1), bool(t.get("real"))))
    if not slots:
        sys.exit("No sard/scanNN_high.jpg targets in " + a.scenario)

    frames = find_frames(a.sard)
    if not frames:
        sys.exit("No Pascal VOC annotations with images found below " + a.sard)
    pool = stems_in(a.eval_list, frames) if a.eval_list else sorted(frames)
    print(f"{len(frames)} annotated frames, choosing from {len(pool)}")

    rng, taken = random.Random(a.seed), []
    need_down = sum(r for _, r in slots)
    down = pick(frames, pool, True, need_down, rng, taken, a.gap)
    up = pick(frames, pool, False, len(slots) - need_down, rng, taken, a.gap)
    if len(down) < need_down or len(up) < len(slots) - need_down:
        sys.exit(f"Not enough frames: wanted {need_down} with someone down and {len(slots) - need_down} without, "
                 f"found {len(down)} and {len(up)}. Try a smaller --gap or a longer --eval-list.")

    model = Yolox(a.model, legacy=a.legacy, decoded={"auto": None, "yes": True, "no": False}[a.decoded])
    os.makedirs(a.out, exist_ok=True)
    manifest = {"_about": {
        "model": os.path.basename(a.model), "conf": a.conf,
        "box": "[x, y, w, h], top-left corner and size as fractions of the image",
        "chip": "Real aerial photo: SARD dataset (actors), CC BY 4.0",
        "note": "Photo from the SARD dataset (Sambolek and Ivasic-Kos, University of Rijeka, CC BY 4.0): actors "
                "playing missing and injured people, filmed by a drone. Boxes are from a YOLOX person detector; on a "
                "low-resolution scan they are the boxes it found on the drone's full-resolution frame, without "
                "scores. Check them against the image."}}
    rows = []
    for scan, real in slots:
        stem = (down if real else up).pop(0)
        f = frames[stem]
        img = Image.open(f["image"]).convert("RGB")
        if img.size != (1920, 1080):
            img = img.resize((1920, 1080), Image.LANCZOS)
        img.save(os.path.join(a.out, scan + "_high.jpg"), quality=90)
        img.resize(LOW_SIZE, Image.LANCZOS).save(os.path.join(a.out, scan + "_low.jpg"), quality=85)
        W, H = img.size
        dets = model.detect(img, a.conf)
        high = [{"label": "person", "score": round(d[4], 3), "box": norm(d, W, H)} for d in dets]
        low_src = dets or model.detect(img, 0)[:1]
        low = [{"label": "possible person", "box": norm(d, W, H)} for d in low_src]
        manifest[f"sard/{scan}_high.jpg"] = high
        manifest[f"sard/{scan}_low.jpg"] = low
        poses = sorted(set(f["poses"]))
        rows.append([scan, stem, "casualty" if real else "no casualty", len(f["poses"]), " ".join(poses), len(high)])
        print(f"{scan}: {stem:>12}  {'casualty' if real else 'no casualty':12} people {len(f['poses'])} "
              f"({', '.join(poses) or 'none'}), boxes {len(high)}")

    with open(os.path.join(a.out, "detections.json"), "w", encoding="utf-8") as fh:
        json.dump(manifest, fh, indent=1)
    key = a.out.rstrip("/\\") + "_frames.csv"
    with open(key, "w", newline="", encoding="utf-8") as fh:
        w = csv.writer(fh)
        w.writerow(["scan", "sard_frame", "truth", "people", "poses", "boxes"])
        w.writerows(rows)
    print(f"Wrote {len(slots)} scans to {a.out}\nAnswer key (keep out of the served folder): {key}")


if __name__ == "__main__":
    main()
