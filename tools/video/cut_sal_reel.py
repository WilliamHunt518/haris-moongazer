#!/usr/bin/env python3
"""cut_sal_reel.py STUDIES_DIR MEDIA_DIR: cut the site media from the clips make_sal_reel.sh records.

  sal_reel.mp4        one Sea, air and land video: each area's operator moment, then its vehicles at work (4x)
  hero_<area>.mp4     map-only loops of the vehicles at work, for the backdrop at the top of the page
  overview.mp4        the top video: overview_base.mp4 (the earlier features) with two Sea, air and land shots added
  roles.mp4           the Multiple roles clip, operator and analyst on the use case, trading the big screen
Each .mp4 gets a .webp poster (hero loops a .jpg)."""
import json, os, subprocess, sys, tempfile
S, M = sys.argv[1], sys.argv[2]
T = tempfile.mkdtemp()
CAPTIONS = False   # Will: no area captions
FONT = next((f for f in ['/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf',
                         '/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf'] if os.path.exists(f)), None)
def ff(*a): subprocess.check_call(['ffmpeg', '-y', '-loglevel', 'error', *a])
def marks(c):
    j = json.load(open(f'{S}/{c}.marks.json')); return j['marks'], j['duration']
def label(text):
    if not FONT or not CAPTIONS: return ''
    t = text.replace(':', r'\:').replace("'", '')
    return (f",drawtext=fontfile={FONT}:text='{t}':x=28:y=h-th-40:fontsize=34:fontcolor=0x1d2a44"
            f":box=1:boxcolor=white@0.92:boxborderw=14")
def seg(c, a, b, name, text):
    out = f'{T}/{name}.mp4'
    ff('-ss', f'{max(0, a):.2f}', '-to', f'{b:.2f}', '-i', f'{S}/{c}.mp4',
       '-vf', 'scale=1920:1080,fps=30' + label(text), '-an', '-c:v', 'libx264', '-crf', '17', '-pix_fmt', 'yuv420p', out)
    return out
AREAS = [('village', 'Lyndhurst: drones and trucks on village roads'),
         ('cliffs', 'Beachy Head: boats patrol the cliffs'),
         ('lake', 'Windermere: boats take the water reports')]
parts, moves = [], {}
for a, text in AREAS:
    c = f'feature-sal-reel-{a}'
    if not os.path.exists(f'{S}/{c}.mp4'): print('no', c); continue
    m, d = marks(c)
    if a == 'village':                     # the video opens on the trucks under way
        pass
    elif a == 'cliffs' and 'patrols' in m:   # the operator draws the boats' patrols along the cliff edge
        parts.append(seg(c, m['patrols'] - 7.5, m['patrols'], f'{a}_op', text))
    else:                                  # the operator pans and draws the first search area
        parts.append(seg(c, m['panned'] - 2.6, m['area1'] + 0.4, f'{a}_op', text))
    end = min(m.get('end', d), m['move'] + 11, m['zoom'] + 5 if 'zoom' in m else 1e9)
    parts.append(seg(c, m['move'], end, f'{a}_move', text))
    moves[a] = (c, m['move'], end)
if parts:
    subprocess.check_call(['python3', os.path.join(os.path.dirname(__file__), 'assemble.py'), f'{T}/reel.mp4', *parts])
    ff('-i', f'{T}/reel.mp4', '-vf', 'scale=1280:-2', '-an', '-c:v', 'libx264', '-preset', 'slow', '-crf', '28',
       '-pix_fmt', 'yuv420p', '-movflags', '+faststart', f'{M}/sal_reel.mp4')
    ff('-ss', '4', '-i', f'{M}/sal_reel.mp4', '-frames:v', '1', '-c:v', 'libwebp', '-quality', '78', f'{M}/sal_reel.webp')
# Backdrop loops: the map only (no side panel, overlay panel, speed label or credits)
for a, (c, s0, e0) in moves.items():
    ff('-ss', f'{s0 + 0.5:.2f}', '-to', f'{e0:.2f}', '-i', f'{S}/{c}.mp4', '-vf',
       'crop=iw*0.5:ih*0.74:iw*0.12:ih*0.17,scale=880:-2', '-an', '-c:v', 'libx264', '-preset', 'slow', '-crf', '30',
       '-pix_fmt', 'yuv420p', '-movflags', '+faststart', f'{M}/hero_{a}.mp4')
    ff('-ss', '1', '-i', f'{M}/hero_{a}.mp4', '-frames:v', '1', '-q:v', '4', f'{M}/hero_{a}.jpg')
# The top video: the earlier features, then the village trucks and the cliff patrols
base = f'{M}/overview_base.mp4'
add = [seg(moves[a][0], moves[a][1], min(moves[a][2], moves[a][1] + 7), f'ov_{a}', '') for a in ('village', 'cliffs') if a in moves]
if os.path.exists(base) and add:
    subprocess.check_call(['python3', os.path.join(os.path.dirname(__file__), 'assemble.py'), f'{T}/ov.mp4', base, *add])
    ff('-i', f'{T}/ov.mp4', '-vf', 'scale=1600:-2', '-an', '-c:v', 'libx264', '-preset', 'slow', '-crf', '27',
       '-pix_fmt', 'yuv420p', '-movflags', '+faststart', f'{M}/overview.mp4')
    ff('-ss', '1', '-i', f'{M}/overview.mp4', '-frames:v', '1', '-c:v', 'libwebp', '-quality', '80', f'{M}/overview.webp')
# Multiple roles
c = 'feature-roles'
if os.path.exists(f'{S}/{c}.mp4'):
    m, d = marks(c)
    # start once the scenario has started (the intro box is gone); the poster time is then relative to the cut
    t0 = max(0, m.get('start', 0) + 0.3)
    ff('-ss', f'{t0:.2f}', '-i', f'{S}/{c}.mp4', '-vf', 'scale=1600:-2', '-an', '-c:v', 'libx264', '-preset', 'slow', '-crf', '27',
       '-pix_fmt', 'yuv420p', '-movflags', '+faststart', f'{M}/roles.mp4')
    ff('-ss', f"{m.get('highres', 40) + 2 - t0:.2f}", '-i', f'{M}/roles.mp4', '-frames:v', '1', '-c:v', 'libwebp', '-quality', '78', f'{M}/roles.webp')
print('cut', sorted(f for f in os.listdir(M) if f.startswith(('sal_reel', 'hero_', 'overview', 'roles'))))
