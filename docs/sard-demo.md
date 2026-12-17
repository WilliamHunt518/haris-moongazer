# SARD demo: real aerial scans with a trained detector

`web/scenarios/SARD_Demo.json` is the Resolution study layout (eight targets on Southampton Common, low-resolution
scans first and a high-resolution revisit on request) with **real aerial photos** in place of the staged ones, and boxes
from a YOLOX person detector fine-tuned on those photos.

The photos and the model are not in this repository. Without them the scenario still loads, but its scans are missing.

## Where the pieces come from

| Piece | Source | Licence |
|---|---|---|
| Frames | SARD, Search and Rescue Aerial Dataset (Sambolek and Ivasic-Kos, University of Rijeka), [Zenodo record 24034563](https://zenodo.org/records/24034563): about 2,000 drone frames at 1920 x 1080 of actors playing missing and injured people, labelled by pose | CC BY 4.0: credit the authors (the viewer and scenario do) |
| Detector | YOLOX-M ([Megvii-BaseDetection/YOLOX](https://github.com/Megvii-BaseDetection/YOLOX)) fine-tuned on SARD, one class "person", exported to ONNX. Release `sard-yolox-m-v1` of the private `familiar-atak` repository (zip with the ONNX, the PyTorch weights, the resumable checkpoint, the scene split and the training code) | Apache-2.0 (YOLOX); the weights are ours |

Both allow any use, commercial included. Ultralytics YOLO (AGPL-3.0) and VisDrone (non-commercial) are deliberately not used.

## Build the image folder

```
pip install onnxruntime numpy pillow
python tools/detect/prepare_sard.py --sard <unzipped SARD> --model <sard_yolox_m.onnx> --eval-list <split file>
```

This writes `datasets/SARD/haris/` (git-ignored): `scanNN_high.jpg` (the full frame), `scanNN_low.jpg` (384 x 216, like
the study's low-resolution scans) and `detections.json`. The answer key (`datasets/SARD/haris_frames.csv`: which SARD
frame each scan is, and its truth) goes next to the folder, not in it, because the folder is served to the browser.

- A target with `"real": true` gets a frame with someone lying or sitting on the ground (lying first); `"real": false`
  gets one where nobody is down (people standing or walking, or no one). So "casualty or not" is a judgement about
  pose, which a person detector alone does not make.
- `--eval-list` takes the training run's split file (any format: frame names are picked out of it). Use the held-out
  scenes so the demo shows the model on frames it has not trained on. Chosen frames are at least `--gap` (30) frame
  numbers apart; `--seed` repeats a choice.
- High-resolution scans show the model's boxes with scores (cut-off `--conf`, 0.3). Low-resolution scans show the
  same boxes without scores, labelled "possible person": the drone's detector ran on its full frame and sent a
  compressed picture with the boxes. Every low-resolution scan has at least one box (the best candidate at any score).

## Run it

The server serves the folder at `images/sard/`. It looks in `HARIS_SARD_DIR` (or `-Dharis.sardDir`), else in
`../datasets/SARD/haris` relative to `server/`, which is where the script writes by default. So on a machine where the
script has run, `./gradlew run` and "Browse all scenarios" > `SARD_Demo.json` is enough. Use the Modern look: the
Classic one has no boxes.

The online demo does not carry the SARD frames.

## How good is the detector

Trained 17 Dec 2026 on an RTX 5070 (50 epochs, 48 minutes; best checkpoint epoch 40), whole frame at 1280 px, about
21 ms a frame on that GPU. Split by location so neighbouring video frames never straddle train and test: training
1,499 frames (meadow, car park and road, tall grass), validation 197 (roadside), test 263 (quarry).
People found at score 0.3 and box overlap (IoU) 0.3:

| | Stock YOLOX-M, 640 px tiles | Fine-tuned |
|---|---|---|
| Roadside (validation) | 67%, 8 false alarms | 97%, 24 false alarms |
| Quarry (test) | 37%, 29 false alarms | 79%, 124 false alarms |
| Quarry, lying | 0 of 14 | 13 of 14 |

The roadside was used to choose the checkpoint, so the quarry is the fairer test. Its false alarms are mostly rocks
(the training footage has no rock piles) and a dog. Only one dataset has been tried.
