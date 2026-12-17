# Trained detector on real drone frames (SARD demo)

A View Scans mission where the scans are real drone images and the boxes come from a person detector trained on drone footage of search and rescue exercises. The operator decides whether each scan shows a casualty, with the detector as a fallible helper.

Launch page, **Resolution study**, variant **Trained detector on real drone frames** (`SARD_Demo.json`, Modern look). The map, drones and revisits work as in the Resolution study.

## Set-up

The model and the images are not in this repository. Until they are prepared, the mission text says what is missing.

1. Make a folder `local-data/sard/` in the repository root (git-ignored), and unzip into it:
   - **The images:** `SARD-fixed.zip` (4.8 GB) from [Zenodo](https://zenodo.org/records/24034563).
   - **The detector:** `sard_yolox_m_best.onnx`, which is in the bundle of the `sard-yolox-m-v1` release. The release is not public: ask the maintainer of this fork.

   Any layout inside the folder is fine; the tool searches sub-folders. To keep them elsewhere, pass `--data`.
2. Prepare the scans (a few seconds, on the CPU):

   ```
   pip install onnxruntime numpy pillow
   python tools/detect/sard_demo.py                     # or --data D:/somewhere/sard
   ```

3. Start HARIS (`cd server`, `./gradlew run`) and launch the variant.

The tool writes `server/web/images/SARD/`, also git-ignored. Nothing else needs the model: neither the server nor the browser runs it.

## What the operator sees

Twelve scans, listed in `tools/detect/sard_demo_frames.json`, each a 1280 x 720 cut from a SARD frame. They were picked by hand to show how the detector behaves, so they say nothing about how often it is right:

| Scans | Detector |
|---|---|
| 7 with a person lying or sitting | finds someone in 6, misses the person in 1 |
| 5 with nobody | correctly empty in 3, boxes a rock in 2 |

All twelve come from places the detector was not trained on. The compressed scan carries the same boxes as the sharp one, because the drone would run the detector on its own full-resolution frame before sending a small image. On the compressed scan they are labelled "possible person" and have no score, since a score could give the answer away before anyone looks. Every compressed scan has at least one box (the best candidate at any score, of at least person size and wholly inside the scan), because in the story the drone flagged something there. Every scan carries a small "Real drone image: SARD dataset (actors), CC BY 4.0" line, and the Detections panel explains the boxes (or says nothing was detected).

To choose the scans automatically instead of using the hand-picked list, run `python tools/detect/sard_demo.py --pick --eval-list sard_val.json sard_test.json` (the validation and test split files from the training bundle; never `sard_train.json`, whose scenes the model was trained on). It reads the SARD annotations and rewrites `sard_demo_frames.json` so each scan matches its target's `real` flag in the scenario: someone lying or sitting in the crop (lying first), or nobody at all in it. `--seed` repeats a choice and `--gap` (30) keeps scans away from neighbouring video frames. The hand-picked list remains the recommended one.

On the launch page the variant is hidden until `images/SARD/detections.json` exists, so the public demo, which has no SARD images, does not offer it.

## The detector

YOLOX-M (COCO weights, Apache-2.0) fine-tuned on SARD for one class, person, at 1280 x 736. It was trained on the meadow, car park and tall-grass footage. On the held-out footage, at score 0.3 and IoU 0.3:

| Location | People found | False alarms |
|---|---|---|
| Quarry (263 frames), not used in training or model selection | 432 of 548 (79%) | 124, mostly rocks |
| Roadside (197 frames), used to choose the best checkpoint | 551 of 567 (97%) | 24 |

It has not been tried on footage from another source.

## Images and licence

SARD: S. Sambolek and M. Ivasic-Kos, "Automatic Person Detection in Search and Rescue Operations Using Deep CNN Detectors", *IEEE Access*, 2021, [doi:10.1109/ACCESS.2021.3063681](https://doi.org/10.1109/ACCESS.2021.3063681). Licensed CC BY 4.0; keep the credit if you show or share the scans. The people in the images are actors.

## Using other images

The same parts work for any image set that cannot be committed: put a `detections.json` in its folder under `server/web/images/` (the [viewer](architecture.md#sensor-viewer) looks there too) and give the scenario a [`localData`](scenarios.md#localdata) key.
