#!/usr/bin/env python3
"""build_tour.py STUDIES_DIR MEDIA_DIR: the site's feature tour (MEDIA_DIR/tour.mp4), in Will's order (14 Dec 2026):
a quick allocation, sea/air/land, both kinds of heatmap, package delivery, scans, then more sea/air/land. Each part has
a plain title in the corner (what it is, no marketing). The allocation and the first sea/air/land shot come from the
live Lyndhurst recording (feature-sal-reel-village in STUDIES_DIR); the rest from the clips already in MEDIA_DIR."""
import json, os, subprocess, sys, tempfile
S, M = sys.argv[1], sys.argv[2]
T = tempfile.mkdtemp()
HERE = os.path.dirname(os.path.abspath(__file__))
FONT = next((f for f in ['/usr/share/fonts/opentype/inter/Inter-Bold.otf',
                         '/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf'] if os.path.exists(f)), None)
def ff(*a): subprocess.check_call(['ffmpeg', '-y', '-loglevel', 'error', *a])
def title(t):
    if not FONT or not t: return ''
    t = t.replace(':', r'\:').replace("'", '')
    return (f",drawtext=fontfile={FONT}:text='{t}':x=36:y=h-th-48:fontsize=44:fontcolor=0x1d2a44"
            f":box=1:boxcolor=white@0.94:boxborderw=18")
n = 0
def seg(src, a, b, t):
    global n; n += 1; out = f'{T}/{n:02d}.mp4'
    ff('-ss', f'{max(0, a):.2f}', '-to', f'{b:.2f}', '-i', src, '-vf', 'scale=1920:1080,fps=30' + title(t),
       '-an', '-c:v', 'libx264', '-crf', '17', '-pix_fmt', 'yuv420p', out)
    return out
def dur(f): return float(subprocess.check_output(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', f]))
parts = []
v = f'{S}/feature-sal-reel-village.mp4'
if os.path.exists(v):
    m = json.load(open(v.replace('.mp4', '.marks.json')))['marks']
    A = 'Allocating tasks to the swarm'
    parts.append(seg(v, m['panned'] - 0.5, m['area1'] + 0.3, A))                  # the operator draws an area
    parts.append(seg(v, m['allocated'] - 2.4, m['allocated'] + 0.8, A))           # runs the planner and confirms
    parts.append(seg(v, m['move'], min(m['end'], m.get('zoom', m['move']) + 5), 'Combined sea, air and land assets'))
H = 'Heatmap views of the swarm'
parts.append(seg(f'{M}/heat_lens.mp4', 0, dur(f'{M}/heat_lens.mp4'), H))
parts.append(seg(f'{M}/heat_teams.mp4', 0, dur(f'{M}/heat_teams.mp4'), H))
parts.append(seg(f'{M}/pfm_live.mp4', 0, dur(f'{M}/pfm_live.mp4'), 'Predictive modelling of missions'))
parts.append(seg(f'{M}/resolution.mp4', 0, dur(f'{M}/resolution.mp4'), 'Reviewing drone scans'))
# The cliffs: the operator draws the boats' patrols, then they sail them (from the site's Sea, air and land video)
r = f'{M}/sal_reel.mp4'
parts.append(seg(r, 11.4, min(dur(r), 23.6), 'Combined sea, air and land assets'))
subprocess.check_call(['python3', os.path.join(HERE, 'assemble.py'), f'{T}/tour.mp4', *parts])
ff('-i', f'{T}/tour.mp4', '-vf', 'scale=1600:-2', '-an', '-c:v', 'libx264', '-preset', 'slow', '-crf', '26',
   '-pix_fmt', 'yuv420p', '-movflags', '+faststart', f'{M}/tour.mp4')
ff('-ss', '2', '-i', f'{M}/tour.mp4', '-frames:v', '1', '-c:v', 'libwebp', '-quality', '80', f'{M}/tour.webp')
print('tour', round(dur(f'{M}/tour.mp4'), 1), 's')
