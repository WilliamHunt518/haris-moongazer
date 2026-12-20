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

The twelve scans are listed in sard_demo_frames.json (hand-picked). To choose them automatically instead, from the
annotations, so each scan matches its target's "real" flag in the scenario (someone lying or sitting in the crop, or
nobody down), add --pick, ideally with --eval-list <the training run's split file> to use only held-out scenes:

    python tools/detect/sard_demo.py --pick --eval-list local-data/sard/sard_val.json local-data/sard/sard_test.json

(the validation and test split files from the training bundle; never sard_train.json, whose scenes the model saw).
The hand-picked list is the better demo: --pick's "no casualty" crops avoid people altogether, but it cannot judge
what else is in them.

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
MIN_BOX = 24                # smallest box (px in the frame) used for a compressed scan's fallback box


def find(data, name):
    return next(iter(sorted(data.rglob(name))), None) if data.is_dir() else None


def raw(sess, img):
    """Every candidate in a whole frame: boxes [x1, y1, x2, y2] in its pixels, and person scores."""
    import numpy as np
    from PIL import Image
    r = min(NET_W / img.width, NET_H / img.height)
    w, h = round(img.width * r), round(img.height * r)
    x = np.full((NET_H, NET_W, 3), 114, np.float32)     # padded at the right and bottom, 0-255, BGR: as in training
    x[:h, :w] = np.asarray(img.resize((w, h), Image.BILINEAR))[:, :, ::-1]
    out = sess.run(None, {sess.get_inputs()[0].name: x.transpose(2, 0, 1)[None]})[0][0]   # cx, cy, w, h, obj, person
    score = out[:, 4] * out[:, 5]
    b = np.concatenate([out[:, :2] - out[:, 2:4] / 2, out[:, :2] + out[:, 2:4] / 2], 1) / r
    return b, score


def detect(boxes, score, conf, iou=0.45):
    """People as [x1, y1, x2, y2, score] after non-maximum suppression, best first."""
    b, score = boxes[score >= conf], score[score >= conf]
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


def best_in_crop(boxes, score, x0, y0, size=CROP):
    """The single highest-scoring candidate inside the crop, at any score, as [x1, y1, x2, y2, score]. Only boxes of
    at least person size (MIN_BOX px) lying wholly inside the crop count, so the box is never a sliver at an edge."""
    import numpy as np
    w, h = boxes[:, 2] - boxes[:, 0], boxes[:, 3] - boxes[:, 1]
    inside = ((boxes[:, 0] >= x0) & (boxes[:, 2] <= x0 + size[0]) & (boxes[:, 1] >= y0) & (boxes[:, 3] <= y0 + size[1])
              & (w >= MIN_BOX) & (h >= MIN_BOX))
    if not inside.any():
        return []
    i = int(np.argmax(np.where(inside, score, -1)))
    return [[*map(float, boxes[i]), float(score[i])]]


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


# ---------------------------------------------------------------------------------------------------------------
# --pick: choose the frames and crops automatically from the SARD annotations (instead of the hand-picked list)

LYING, SITTING = {"laying_down", "lying", "lying_down", "laying"}, {"seated", "sitting", "sit"}


def annotations(data):
    """{frame: [(pose, x1, y1, x2, y2)]} from the Pascal VOC files under data (fog/snow/blur copies skipped)."""
    import xml.etree.ElementTree as ET
    out = {}
    for f in data.rglob("*.xml"):
        if any("corr" in p.lower() for p in f.parts):
            continue
        try:
            t = ET.parse(f).getroot()
        except ET.ParseError:
            continue
        if t.tag != "annotation":
            continue
        stem = Path((t.findtext("filename") or f.name).strip()).stem
        objs = []
        for o in t.findall("object"):
            b = o.find("bndbox")
            if b is not None:
                objs.append(((o.findtext("name") or "").strip().lower(),
                             *[float(b.findtext(k)) for k in ("xmin", "ymin", "xmax", "ymax")]))
        out[stem] = objs
    return out


def pick_frames(data, scenario, eval_list, seed, gap):
    """One frame and crop per scenario target: someone lying or sitting in the crop for "real": true (lying first),
    nobody at all in it for "real": false (someone standing would make the right answer unclear). Frames come from
    the eval_list files (the held-out scenes) when given."""
    import random
    import re
    ann = annotations(data)
    if not ann:
        sys.exit(f"No Pascal VOC annotations under {data}")
    pool = sorted(ann)
    if eval_list:
        names = set()
        for f in eval_list:
            names |= set(re.findall(r"[A-Za-z0-9_\-]+", f.read_text(encoding="utf-8", errors="replace")))
        pool = [s for s in pool if s in names]
    rng = random.Random(seed)
    rng.shuffle(pool)
    W, H = CROP
    num = lambda s: int(re.sub(r"\D", "", s) or 0)
    used, scans = [], []
    targets = [t for t in json.loads(scenario.read_text(encoding="utf-8"))["targets"]
               if re.match(r"SARD/(scan-\d+)-high\.jpg$", t.get("highRes", ""))]
    for t in targets:
        scan = re.match(r"SARD/(scan-\d+)-high", t["highRes"]).group(1)
        want = bool(t.get("real"))
        cands = sorted(pool, key=lambda s: -sum(o[0] in LYING for o in ann[s])) if want else pool
        for s in cands:
            if any(abs(num(s) - u) < gap for u in used):
                continue
            down = [o for o in ann[s] if o[0] in LYING or o[0] in SITTING]
            if want and down:
                o = rng.choice([o for o in down if o[0] in LYING] or down)
                cx, cy = (o[1] + o[3]) / 2, (o[2] + o[4]) / 2
                x0 = int(min(max(cx - W * rng.uniform(0.25, 0.75), 0), 1920 - W))
                y0 = int(min(max(cy - H * rng.uniform(0.25, 0.75), 0), 1080 - H))
            elif not want:
                spots = [(x, y) for x in (0, 320, 640) for y in (0, 180, 360)   # no one at all overlapping the crop
                         if not any(o[3] > x and o[1] < x + W and o[4] > y and o[2] < y + H for o in ann[s])]
                if not spots:
                    continue
                x0, y0 = rng.choice(spots)
            else:
                continue
            used.append(num(s))
            scans.append({"scan": scan, "frame": s, "crop": [x0, y0]})
            break
        else:
            sys.exit(f"No frame left for {scan} ({'casualty' if want else 'no casualty'}): try a smaller --gap")
    return scans


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--data", type=Path, default=ROOT / "local-data" / "sard", help="folder with the model and the images")
    ap.add_argument("--out", type=Path, default=ROOT / "server" / "web" / "images" / "SARD")
    ap.add_argument("--conf", type=float, default=0.3, help="minimum score")
    ap.add_argument("--pick", action="store_true",
                    help="choose frames and crops from the SARD annotations and rewrite sard_demo_frames.json")
    ap.add_argument("--eval-list", type=Path, nargs="+",
                    help="with --pick: the held-out split files (any format), e.g. sard_val.json sard_test.json; "
                         "never the training split")
    ap.add_argument("--seed", type=int, default=7, help="with --pick: repeatable choice")
    ap.add_argument("--gap", type=int, default=30, help="with --pick: minimum frame-number gap between scans")
    a = ap.parse_args()

    frames_file = Path(__file__).parent / "sard_demo_frames.json"
    if a.pick:
        scans = pick_frames(a.data, ROOT / "server" / "web" / "scenarios" / "SARD_Demo.json", a.eval_list, a.seed, a.gap)
        doc = json.loads(frames_file.read_text(encoding="utf-8"))
        doc["scans"] = scans
        doc["_about"] = ("SARD frames shown by SARD_Demo.json: image name, and the top-left corner of the 1280 x 720 "
                         "scan cut from it. Chosen by sard_demo.py --pick (seed %d) to match each target's real flag." % a.seed)
        frames_file.write_text(json.dumps(doc, indent=2) + "\n", encoding="utf-8")
        print(f"Picked {len(scans)} scans into {frames_file}")
    frames = json.loads(frames_file.read_text(encoding="utf-8"))["scans"]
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
                         "box": "[x, y, w, h], top-left corner and size as fractions of the image",
                         "chip": "Real drone image: SARD dataset (actors), CC BY 4.0",
                         "note": "Real drone image from the SARD dataset (Sambolek and Ivasic-Kos, CC BY 4.0): actors "
                                 "playing missing and injured people. Boxes come from a person detector trained on "
                                 "similar footage; it misses people and sometimes boxes rocks. On a compressed scan "
                                 "the boxes are the ones it found on the drone's full frame, shown without scores."}}
    for f in frames:
        img = Image.open(first.parent / (f["frame"] + ".jpg")).convert("RGB")
        x0, y0 = f["crop"]
        boxes, score = raw(sess, img)
        dets = in_crop(detect(boxes, score, a.conf), x0, y0)
        scan = img.crop((x0, y0, x0 + CROP[0], y0 + CROP[1]))
        scan.save(a.out / f"{f['scan']}-high.jpg", quality=92)
        scan.resize(LOW, Image.BILINEAR).save(a.out / f"{f['scan']}-low.jpg", quality=40)
        result[f"SARD/{f['scan']}-high.jpg"] = dets
        # The drone runs the detector on its full frame and sends the compressed scan with the same boxes. They carry
        # no score (a score could give the answer away before anyone looks) and every compressed scan has at least
        # one, the best candidate at any score, because in the scenario's story the drone flagged something there.
        low = dets or in_crop(best_in_crop(boxes, score, x0, y0), x0, y0)
        result[f"SARD/{f['scan']}-low.jpg"] = [{"label": "possible person", "box": d["box"]} for d in low]
        print(f"{f['scan']}  {f['frame']}  {len(dets)} detected")
    # Written last: HARIS takes this file as the sign that the demo is ready
    (a.out / "detections.json").write_text(json.dumps(result, indent=1), encoding="utf-8")
    print(f"Wrote {a.out}\nNow start HARIS and launch Resolution study, variant 'Trained detector on real drone frames'.")


if __name__ == "__main__":
    main()
