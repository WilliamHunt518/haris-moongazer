#!/usr/bin/env python3
# study_readme.py <studies out dir> <deliverables dir>: write the README.md that goes with the study clips.
import json, os, subprocess, sys
src, dst = sys.argv[1], sys.argv[2]
B = "https://williamhunt518.github.io/haris-moongazer/demos/"
def dur(f):
    return float(subprocess.check_output(["ffprobe","-v","error","-show_entries","format=duration","-of","csv=p=0",f]))
C = [
 ("paper-swarm-size-workload","task","A 12-drone episode: one drone disappears, the operator presses Space, then answers which colour vanished and rates workload and confidence. The next episode starts.","Real time"),
 ("paper-swarm-size-workload","size-change","Consecutive episodes with the swarm jumping from 8 to 20 drones and back to 12; the colour and workload review comes at the end.","Real time"),
 ("paper-user-study-predictive-modelling","with-prediction","Delivery mission with the completion-time estimate on: the operator adds drones as soon as it shows the mission running late and keeps adjusting the fleet; deliveries finish in time, a little over budget.","4x throughout"),
 ("paper-user-study-predictive-modelling","without-prediction","Same mission with no estimate: the operator adds drones late, once deliveries are visibly behind.","4x throughout"),
 ("paper-visualisation-quality","search-and-classify","The operator draws four search areas, runs auto-allocation, then opens scans and classifies each as a real or false target.","Simulation 4x"),
 ("paper-visualisation-quality","high-res-request","A low-resolution scan, a request for a high-resolution revisit, the drone flying back, and the sharp image arriving.","Simulation 4x; the wait for the revisit plays a further 2x (8x overall)"),
 ("paper-aamas-demo","overview","Drones scout the area; targets appear as they are found, and the operator opens one and classifies it.","Real time"),
 ("paper-aamas-demo","classify-early","The operator opens a target while its image is still blurry, watches it sharpen live, and decides as soon as it is clear.","Real time"),
 ("paper-aamas-demo","human-vs-auto","The same scouting mission run first with a human classifying targets, then with automatic classification.","2x throughout"),
 ("paper-adaptive-workload","heatmap","The operator moves the workload slider from 2 up to 5 and back; at high workload the map switches to a heatmap view, and at low workload back to individual drones.","2x throughout"),
 ("paper-digital-twin","operator","The operator's view of the disaster-response mission: drones search, and the operator toggles the explored area, hazard, uncertainty and range overlays.","Simulation 4x"),
 ("paper-digital-twin","analyst","Scans arrive and are triaged as high, medium or low priority; the map then shows each target's priority.","Simulation 4x; setup 3x"),
 ("paper-digital-twin","ground-teams","Ground vehicles respond to triaged targets, driving to them in priority order.","Simulation 4x; whole clip 2x (8x overall)"),
]
L = {"paper-swarm-size-workload":"The disappearance and the operator's reaction.",
     "paper-user-study-predictive-modelling":"The estimate updating after Add Agent.",
     "paper-visualisation-quality":"The same scan in low, then high resolution.",
     "paper-aamas-demo":"A target's image sharpening in the popup.",
     "paper-adaptive-workload":"The switch to the heatmap as workload rises."}
rows=[]
for pid, clip, what, sp in C:
    f=f"{pid}-{clip}.mp4"; p=os.path.join(dst,f)
    d=dur(p) if os.path.exists(p) else 0
    rows.append(f"| `{f}` | {d:.0f} s | {sp} | {what} |")
loops=[]
for pid, what in L.items():
    p=os.path.join(dst,pid+"-loop.mp4")
    if os.path.exists(p): loops.append(f"| `{pid}-loop.mp4` | {dur(p):.0f} s | {os.path.getsize(p)/1e6:.1f} MB | {what} |")
ids=["paper-swarm-size-workload","paper-user-study-predictive-modelling","paper-predictive-formal-modelling-demo","paper-successful-swarms-roman","paper-visualisation-quality","paper-aamas-demo","paper-adaptive-workload","paper-digital-twin"]
notes={"paper-predictive-formal-modelling-demo":"Same clips as paper-user-study-predictive-modelling (same mission).",
"paper-successful-swarms-roman":"Points at the PFM delivery mission and shares its clips.",
"paper-digital-twin":"One person plays both roles; the separate analyst screen is not in this build.",
"paper-swarm-size-workload":"Episodes are 7 s each, so the task clip is under 30 s.",
"paper-visualisation-quality":"The high-res clip is under 30 s.",
"paper-adaptive-workload":"","paper-aamas-demo":"","paper-user-study-predictive-modelling":""}
url=[f"| {i} | {B}{i}/ | Recording | {notes[i]} |" for i in ids]
out=f"""# HARIS study clips

One folder of clips for the paper pages. Every master is H.264, 1920x1080, 30 fps, silent, with no browser chrome or cursor. Each clip `<paper-id>-<clip>.mp4` has a poster `<paper-id>-<clip>-poster.png` (1920x1080). Loops are 1280x720 and under 8 MB.

## Demo URLs

These go live once the demo pages are merged into the HARIS Moongazer site and it redeploys. All are recordings for now; the URLs stay the same if a demo later becomes playable.

| Paper ID | Demo URL | Recording or playable | Notes |
|---|---|---|---|
{chr(10).join(url)}

## Clips

| File | Length | Speed | What it shows |
|---|---|---|---|
{chr(10).join(rows)}

"Simulation 4x" means the simulation itself ran at 4x while the interface was recorded in real time, so drones move faster but clicks and panels look normal. "2x" or "4x throughout" means the recording itself plays faster.

## Loops

| File | Length | Size | What it loops |
|---|---|---|---|
{chr(10).join(loops)}

## Notes

- The clips use the plain grid map. A re-record with Google's map is one command once the key is available to the recorder; the files keep the same names.
- Some clips are shorter than 30 s because the study episodes themselves are short (7 s monitoring episodes, one high-res revisit, three triaged scans).
- The swarm-size review asks which colour disappeared. The study build asked only for workload and confidence; this question was added for the demo and is off unless a scenario turns it on.
- No participant data is shown. Every operator action is scripted.
"""
open(os.path.join(dst,"README.md"),"w").write(out)
print(out)
