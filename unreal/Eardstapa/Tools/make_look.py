"""Makes Eardstapa's trees and materials (Content/Look), from nothing but what ships with the engine. Their results are in
the repository: run this only after changing it, with a renderer (it compiles shaders):

  UnrealEditor-Cmd.exe <full path>/Eardstapa.uproject -run=pythonscript -script=<full path>/Tools/make_look.py
      -EnablePlugins=PythonScriptPlugin,GeometryScripting -unattended -AllowCommandletRendering

With the environment variable LOOK=Wall,Roof it makes only those. The trees need Leaves and Bark in the list too.

The trees are no particular species: nobody has recorded that. Their places, heights and crowns are the data's (Place.cpp).
"""
import math
import os
import random

import unreal

FOLDER = "/Game/Look"
HEIGHT, CROWN = 1500.0, 350.0       # centimetres: the tree that is made; Place.cpp stretches it to each tree's size
KINDS = 4
lib = unreal.MaterialEditingLibrary

NOISE = """
#ifndef HARIS_NOISE
#define HARIS_NOISE
float hash_h(float2 p) { float3 q = frac(float3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return frac((q.x + q.y) * q.z); }
float noise_h(float2 p) { float2 i = floor(p), f = frac(p); f = f * f * (3 - 2 * f);
  return lerp(lerp(hash_h(i), hash_h(i + float2(1, 0)), f.x), lerp(hash_h(i + float2(0, 1)), hash_h(i + 1), f.x), f.y); }
float rough_h(float2 p) { return 0.55 * noise_h(p) + 0.3 * noise_h(p * 2.13 + 7.7) + 0.15 * noise_h(p * 4.31 + 3.1); }
// Noise too fine to be seen from here becomes its average, or it would flicker
float fine_h(float2 p) { float w = max(fwidth(p.x), fwidth(p.y)); return lerp(noise_h(p), 0.5, saturate(w * 1.5 - 0.25)); }
#endif
"""

# rgb and roughness, from P (metres), V (the vertex colour) and R (a number of each tree's own)
GROUND = """
float big = rough_h(P.xy / 38), mid = rough_h(P.xy / 7 + 19), small = fine_h(P.xy / 0.9), blade = fine_h(P.xy / 0.16);
float3 grass = lerp(float3(0.062, 0.125, 0.028), float3(0.135, 0.175, 0.055), smoothstep(0.3, 0.75, big));
grass = lerp(grass, float3(0.17, 0.165, 0.07), 0.45 * smoothstep(0.58, 0.8, mid));
grass *= 0.72 + 0.3 * small + 0.26 * blade;
float3 floor_ = lerp(float3(0.075, 0.052, 0.026), float3(0.04, 0.058, 0.018), smoothstep(0.35, 0.65, mid));
floor_ *= 0.6 + 0.5 * small + 0.3 * blade;
float wood = smoothstep(0.35, 0.65, V.r + 0.5 * (mid - 0.5));
return float4(lerp(grass, floor_, wood), 0.92);
"""
ROAD = """
float patch = rough_h(P.xy / 9), grit = fine_h(P.xy / 0.07), wear = fine_h(P.xy / 0.8);
return float4(float3(0.052, 0.053, 0.056) * (0.75 + 0.45 * patch) * (0.8 + 0.2 * wear + 0.2 * grit), 0.82);
"""
TRACK = """
float patch = rough_h(P.xy / 4), stone = fine_h(P.xy / 0.11), mud = fine_h(P.xy / 0.6);
return float4(lerp(float3(0.20, 0.15, 0.09), float3(0.33, 0.27, 0.18), patch) * (0.65 + 0.35 * mud + 0.3 * stone), 0.95);
"""
WATER = """
return float4(lerp(float3(0.012, 0.03, 0.03), float3(0.03, 0.045, 0.03), rough_h(P.xy / 25)), 0.09);
"""
FOAM = """
float n = 0.6 * rough_h(P.xy / 0.8) + 0.4 * fine_h(P.xy / 0.17);
return 0.95 * pow(V.r, 0.7) * smoothstep(0.62 - 0.6 * V.r, 0.85 - 0.6 * V.r, n);
"""
LEAVES = """
float3 young = float3(0.10, 0.17, 0.028), old = float3(0.038, 0.085, 0.022), warm = float3(0.125, 0.125, 0.03);
float3 c = lerp(old, young, saturate(0.65 * R + 0.5 * V.r - 0.1));
c = lerp(c, warm, 0.6 * smoothstep(0.8, 1.0, frac(R * 7.31)));
return float4(c * (0.35 + 0.8 * V.g), 0.75);
"""
BARK = """
float ridge = fine_h(float2(P.x * 9 + P.y * 9, P.z * 1.3));
return float4(float3(0.085, 0.066, 0.048) * (0.55 + 0.7 * ridge), 0.95);
"""
# U is what make_world.py's building() says of each point, V.r the building's own number, V.g a tenth of its floors
WALL = """
float floors = round(V.g * 10), big = step(2.5, floors), n = V.r;
float3 c = n < 0.45 ? float3(0.21, 0.085, 0.052) : n < 0.65 ? float3(0.17, 0.10, 0.065) : n < 0.82 ? float3(0.33, 0.25, 0.155) : float3(0.50, 0.48, 0.43);
c = lerp(c, frac(n * 7.7) < 0.5 ? float3(0.30, 0.29, 0.27) : float3(0.22, 0.12, 0.08), big);
c *= 0.85 + 0.3 * frac(n * 31.7);
float stain = rough_h(float2(P.x + P.y, P.z + P.x * 0.6 - P.y * 0.6) / 3.5), grain = fine_h(float2(P.x + P.y, P.z * 2 + P.x - P.y) / 0.25);
float row = P.z / 0.075, seen = saturate(1.2 - 2.5 * fwidth(row));
c *= (0.82 + 0.26 * stain) * (0.88 + 0.24 * grain) * (1 + 0.35 * seen * (smoothstep(0.75, 0.9, frac(row)) - 0.18) * step(n, 0.82));
float2 f = frac(U), w = max(fwidth(U), 0.001), half_ = lerp(float2(0.23, 0.23), float2(0.40, 0.25), big), off = abs(f - float2(0.5, 0.56));
float wall = step(0.001, U.x) * step(0, U.y) * step(U.y, floors);
float2 frame = saturate((half_ + float2(0.03, 0.025) - off) / w + 0.5), pane = saturate((half_ - off) / w + 0.5);
float bar = saturate((0.012 - min(off.x, abs(off.x - half_.x * 0.667 * big))) / w.x + 0.5) * saturate(1.5 - w.x * 12);
float room = hash_h(floor(U) + n * 97);
float3 glass = lerp(float3(0.018, 0.024, 0.032), float3(0.16, 0.15, 0.13), 0.7 * step(0.72, room));
c = lerp(c, float3(0.55, 0.55, 0.53), wall * frame.x * frame.y);
float g = wall * pane.x * pane.y * (1 - bar);
c = lerp(c, glass, g);
c = lerp(c, c * 0.72, big * step(0.5, U.y) * saturate((0.035 - min(f.y, 1 - f.y)) / w.y + 0.5));
return float4(c, lerp(0.9, 0.22, g));
"""
ROOF = """
float n = frac(V.r * 13.7), pitched = step(0.5, V.g);
float3 tile = n < 0.4 ? float3(0.085, 0.09, 0.105) : n < 0.75 ? float3(0.185, 0.082, 0.05) : float3(0.115, 0.08, 0.062);
float2 q = U / float2(0.24, 0.3); q.x += 0.5 * fmod(floor(q.y), 2);
float seen = saturate(1.3 - 1.6 * max(fwidth(q.x), fwidth(q.y)));
tile *= lerp(1, (0.75 + 0.5 * hash_h(floor(q) + n * 50)) * lerp(0.55, 1, smoothstep(0, 0.2, frac(q.y))), seen);
tile = lerp(tile, tile * 1.5 + 0.02, saturate((0.14 - U.y) / max(fwidth(U.y), 0.001) + 0.5));
float moss = rough_h(P.xy / 2.3 + n * 40);
tile = lerp(tile, float3(0.07, 0.085, 0.03), 0.35 * smoothstep(0.6, 0.8, moss));
float3 felt = lerp(float3(0.16, 0.16, 0.155), float3(0.30, 0.295, 0.28), n) * (0.75 + 0.45 * rough_h(P.xy / 5)) * (0.9 + 0.2 * fine_h(P.xy / 0.3));
return float4(lerp(felt, tile, pitched), 0.86);
"""
RIPPLES = """
float2 q = P.xy / 1.7; float e = 0.12, t = T * 0.35, w = saturate(1.3 - 2 * max(fwidth(q.x), fwidth(q.y)));
float a = noise_h(q + t) + 0.5 * noise_h(q * 2.7 - t), x = noise_h(q + t + float2(e, 0)) + 0.5 * noise_h((q + float2(e, 0)) * 2.7 - t), y = noise_h(q + t + float2(0, e)) + 0.5 * noise_h((q + float2(0, e)) * 2.7 - t);
return normalize(float3((a - x) * 0.35 * w, (a - y) * 0.35 * w, 1));
"""

# Rain: darker, smoother, and with puddles where the material has them. W is 0 when dry, and then nothing changes
WET = """
float pool = PUDDLES * smoothstep(0.52, 0.6, rough_h(P.xy / 3.5 + 5)) * smoothstep(0.1, 0.5, W);
return float4(A.rgb * lerp(1, lerp(0.55, 0.4, pool), W), lerp(A.a, lerp(0.55, 0.08, pool), W));
"""
PUDDLES = {"Ground": 0.0, "Road": 1.0, "Track": 1.0, "Wall": 0.0, "Roof": 0.0}
# Clouds on a dome: S is the sky behind them, D the sun's disc, L how light the clouds are, K how much of the sky they cover
CLOUDS = """
float3 d = normalize(P - E);
float2 q = d.xy / (max(d.z, 0) + 0.15) * 1.6 + T * 0.004;
float n = 0.7 * rough_h(q) + 0.3 * rough_h(q * 3.7 + 11);
float cover = saturate(smoothstep(1.02 - 1.1 * K, 1.32 - 1.1 * K, n));
return lerp(S + D, L * (0.78 + 0.45 * rough_h(q * 1.4 + 40)), cover);
"""
# Rain in front of any camera: drops falling through five round curtains about it, hidden behind whatever is nearer. In metres
RAIN = """
float3 d = P - E; float depth = length(d); d /= max(depth, 0.001);
float level = max(length(d.xy), 0.001), around = atan2(d.y, d.x) / 6.28318 + 0.5, pixel = 1.4 * View.ViewSizeAndInvSize.z / level, wet = 0;
for (int i = 0; i < 5; i++) {
  float r = 1.3 * pow(1.9, i);
  if (r / level > depth) break;
  float n = floor(6.28318 * r / 0.09), u = around * n + 0.37 * i, z = (E.z + r * d.z / level + T * 8.5) / 1.5, id = floor(u);
  z += hash_h(float2(id, i * 7 + 3)) * 19;
  float row = floor(z), part = frac(z), on = step(hash_h(float2(id + i * 131, row)), 0.05 + 0.45 * K) * step(0.001, K);
  float broad = pixel * n / 6.28318, wide = max(0.05, broad);
  float x = abs(frac(u) - 0.5) / wide;
  wet += on * saturate(1.2 - x) * smoothstep(0, 0.08, part) * smoothstep(0.42, 0.2, part) * min(1, 1.6 * 0.05 / wide + 0.12);
}
return lerp(C.rgb, L, saturate(wet) * 0.55);
"""

# A white-hot thermal picture. The temperatures are stand-ins, one for each kind of thing (APlace::EKind), by night and by day, in
# degrees; nothing is worked out from physics. K is the kind, N the way the surface faces, B its colour, Z how far it is in
# centimetres, D from night to a sunny noon, S towards the sun, F the fog
# How bright a thermal picture is, `see` from 0 to 1, from what the scene has there: its mark and the depth of what is marked,
# the depth of all, the normal, the colour, and the height that is looked at
WARMTH = """
const float2 of[13] = { float2(-6, 2), float2(6, 18), float2(14, 25), float2(9, 21.5), float2(2, 12), float2(14, 21), float2(9, 26), float2(10.5, 15), float2(33, 37), float2(32, 37), float2(20, 28), float2(75, 80), float2(24, 31) };
int k = clamp(int(mark + 0.5), 0, 12);
// Trees aren't marked, as there are so many that drawing them twice takes too long: they are what stands before the marked
// things, or is marked as nothing and nearer than the sky
if (depth < 5e6 && (k == 0 || depth < marked * 0.998 - 5)) k = 7;
float day = saturate(D), t = lerp(of[k].x, of[k].y, day);
if (k == 4) t = lerp(t, 11, saturate(-D));     // at dusk the water is still the coldest, but it keeps its warmth through the night
// The clear sky is far colder than anything on the ground. Shown as cold as it is, all of it would be below the darkest grey and look
// like a missing piece of the picture. So it goes from the haze at the horizon to a little above the darkest overhead
if (k == 0) t = lerp(lerp(4, 15, day), lerp(-3, 10.6, day), pow(saturate(up / 0.8), 0.6));
else if (k != 4) {
  t += (k > 7 ? 1.5 : 6 * day) * (dot(normal, S) - 0.5) + (k > 7 ? 0 : lerp(-2.2, 0.8, day)) * normal.z;     // by night what faces the sky cools the most
  t += 14 * (0.16 - dot(colour, float3(0.3, 0.6, 0.1))) * (k > 7 ? 0.4 : 0.6 + 0.4 * day);
}
if (k > 0) t = lerp(lerp(4, 15, day), t, exp(-depth / 100 * (0.0006 + 0.012 * F * F)));
// The cool things are spread wide: water, leaves and grass are only a few degrees apart
float see = 0.04 + 0.9 * pow(saturate((t - lerp(-4, 10, day)) / lerp(39, 28, day)), 0.7);
"""
HEAT = """
float mark = K.r, marked = X.r, depth = Z.r, up = V.z;
float3 normal = N.xyz, colour = B.rgb;
""" + WARMTH + """
return -0.3 * log(1 - pow(see, 2.2));     // the light that comes out so after the engine's film curve, as measured with a ramp
"""
SENSOR = """
float2 at = GetViewportUV(Parameters), c = at - 0.5, a = float2(O.y, 1);
float r2 = dot(c * a, c * a) / dot(0.5 * a, 0.5 * a);
float2 s = 0.5 + c * (1 + O.z * r2) / (1 + O.z);
int style = int(Y.x + 0.5);
float z = clamp(SceneTextureLookup(ViewportUVToSceneTextureUV(s, PPI_SceneDepth), PPI_SceneDepth, false).r, 1, 1e6); // the sky has no end
float2 ray = float2(s.x - 0.5, 0.5 - s.y) * 2 * O.x / float2(1, O.y);
float3 p = float3(z, z * ray.x, z * ray.y), q = -(M + cross(W, p));
float2 step_ = (q.yz - ray * q.x) / z * float2(1, -O.y) / (2 * O.x) * (z > max(Y.y, 50));
float2 pixel = floor(at * View.ViewSizeAndInvSize.xy);
float2 seed = pixel + frac(G.z * float2(0.7548, 0.5698)) * 977;
float jitter = hash_h(seed + 31) - 0.5;
s -= step_ * (at.y - 0.5) * R;                 // the lower rows are read out later, when it has moved on
float3 sum = 0;
float heat = 0;
for (int i = 0; i < 12; i++) {                 // evenly over the time that the shutter is open
  float2 there = saturate(s + step_ * ((i + 0.5 + jitter) / 12 - 0.5));
  sum += SceneTextureLookup(ViewportUVToSceneTextureUV(there, PPI_PostProcessInput0), PPI_PostProcessInput0, true).rgb;
  if (Y.z > 0.5 && i % 3 == 1) {
    float2 u = ViewportUVToSceneTextureUV(there, PPI_SceneDepth);
    float mark = SceneTextureLookup(u, PPI_CustomStencil, false).r, marked = SceneTextureLookup(u, PPI_CustomDepth, false).r, depth = SceneTextureLookup(u, PPI_SceneDepth, false).r, up = V.z;
    float3 normal = SceneTextureLookup(u, PPI_WorldNormal, false).xyz, colour = SceneTextureLookup(u, PPI_BaseColor, false).rgb;
{WARMTH}    heat += see / 4;
  }
}
float3 rgb = sum / 12 * lerp(1, 1 / ((1 + 0.6 * r2) * (1 + 0.6 * r2)), O.w);
#define BELL_H(o) (hash_h(seed + o) + hash_h(seed * 1.37 + o + 5) + hash_h(seed * 0.71 + o + 11) - 1.5) * 2
float3 grain = BELL_H(0) * 0.75 + (style ? BELL_H(101) : float3(BELL_H(101), BELL_H(211), BELL_H(307))) * 0.6;
rgb += grain * (style == 3 ? max(G.x, 0.35) : G.x) * lerp(0.03, 0.085, G.y) * (1.2 - 0.7 * dot(rgb, float3(0.3, 0.6, 0.1)));
if (style == 2) rgb = pow(1 - pow(saturate(rgb), 1 / 2.2), 2.2);   // turned round as the eye sees it: as light, all would be white
if (style == 3) {                   // the green screen of night vision, through a round tube
  float l = saturate(pow(saturate(dot(rgb, float3(0.3, 0.6, 0.1))), 0.8) * 1.3) * (1 - 0.75 * smoothstep(0.45, 1.05, r2));
  rgb = l * lerp(float3(0.1, 0.95, 0.2), float3(0.7, 1, 0.75), l * l * l);
}
return float4(saturate(rgb) + saturate(C.rgb + Z.r + K.r + X.r + N.xyz + B.rgb) * 1e-6, heat);     // so that all are there to be looked up
""".replace("{WARMTH}", WARMTH)


def fresh(name):
    path = FOLDER + "/" + name
    if unreal.EditorAssetLibrary.does_asset_exist(path):
        unreal.EditorAssetLibrary.delete_asset(path)
    return path


def node(m, kind, **values):
    n = lib.create_material_expression(m, kind)
    for k, v in values.items():
        n.set_editor_property(k, v)
    return n


def code(m, text, out, sources):
    inputs = []
    for name in sources:
        i = unreal.CustomInput()
        i.set_editor_property("input_name", name)
        inputs.append(i)
    c = node(m, unreal.MaterialExpressionCustom, code=text.strip(), output_type=out, preamble=NOISE, inputs=inputs)
    for name, n in sources.items():
        assert lib.connect_material_expressions(n, "", c, name), name
    return c


def material(name, text, extra=(), usage=(), **settings):
    path = fresh(name)
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset(name, FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    for k, v in settings.items():
        m.set_editor_property(k, v)
    # Metres as plain numbers: the place is only 2 km wide, so they are exact enough
    where = node(m, unreal.MaterialExpressionWorldPosition)
    metres = node(m, unreal.MaterialExpressionDivide, const_b=100.0)
    lib.connect_material_expressions(where, "", metres, "A")
    plain = node(m, unreal.MaterialExpressionTruncateLWC)
    lib.connect_material_expressions(metres, "", plain, "")
    sources = {"P": plain}
    if "V" in extra:
        sources["V"] = node(m, unreal.MaterialExpressionVertexColor)
    if "R" in extra:
        sources["R"] = node(m, unreal.MaterialExpressionPerInstanceRandom)
    if "U" in extra:
        sources["U"] = node(m, unreal.MaterialExpressionTextureCoordinate)
    c = code(m, text, unreal.CustomMaterialOutputType.CMOT_FLOAT4, sources)
    wetness = node(m, unreal.MaterialExpressionScalarParameter, parameter_name="Wet", default_value=0.0) if name in PUDDLES else None
    if wetness:
        c = code(m, WET.replace("PUDDLES", str(PUDDLES[name])), unreal.CustomMaterialOutputType.CMOT_FLOAT4, {"P": plain, "A": c, "W": wetness})
    rgb = node(m, unreal.MaterialExpressionComponentMask, r=True, g=True, b=True, a=False)
    rough = node(m, unreal.MaterialExpressionComponentMask, r=False, g=False, b=False, a=True)
    for n in (rgb, rough):
        lib.connect_material_expressions(c, "", n, "")
    lib.connect_material_property(rgb, "", unreal.MaterialProperty.MP_BASE_COLOR)
    lib.connect_material_property(rough, "", unreal.MaterialProperty.MP_ROUGHNESS)
    if name == "Water":
        t = node(m, unreal.MaterialExpressionTime)
        lib.connect_material_property(code(m, RIPPLES, unreal.CustomMaterialOutputType.CMOT_FLOAT3, {"P": plain, "T": t}), "", unreal.MaterialProperty.MP_NORMAL)
    elif name == "Leaves":
        lib.connect_material_property(rgb, "", unreal.MaterialProperty.MP_SUBSURFACE_COLOR)
    if wetness:
        shine = node(m, unreal.MaterialExpressionLinearInterpolate, const_a=0.2, const_b=0.5)
        lib.connect_material_expressions(wetness, "", shine, "Alpha")
        lib.connect_material_property(shine, "", unreal.MaterialProperty.MP_SPECULAR)
    elif name != "Water":
        lib.connect_material_property(node(m, unreal.MaterialExpressionConstant, r=0.2), "", unreal.MaterialProperty.MP_SPECULAR)
    finish(m, name, usage)
    return m


def finish(m, name, usage=()):
    for u in usage:
        lib.set_material_usage(m, u)
    for problem in lib.recompile_material(m) or []:
        unreal.log_error("%s: %s" % (name, problem))
    unreal.EditorAssetLibrary.save_asset(FOLDER + "/" + name)


def metres(m, kind):
    n, by, plain = node(m, kind), node(m, unreal.MaterialExpressionDivide, const_b=100.0), node(m, unreal.MaterialExpressionTruncateLWC)
    lib.connect_material_expressions(n, "", by, "A")
    lib.connect_material_expressions(by, "", plain, "")
    return plain


def weather(name, text, sources, **settings):
    """The dome of clouds and the rain: only what they give off, no surface."""
    fresh(name)
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset(name, FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    for k, v in settings.items():
        m.set_editor_property(k, v)
    inputs = {"P": metres(m, unreal.MaterialExpressionWorldPosition), "E": metres(m, unreal.MaterialExpressionCameraPositionWS),
              "T": node(m, unreal.MaterialExpressionTime),
              "K": node(m, unreal.MaterialExpressionScalarParameter, parameter_name="Amount", default_value=0.0),
              "L": node(m, unreal.MaterialExpressionVectorParameter, parameter_name="Light", default_value=unreal.LinearColor(0.5, 0.5, 0.5, 1))}
    for k, (kind, values) in sources.items():
        inputs[k] = node(m, kind, **values)
    lib.connect_material_property(code(m, text, unreal.CustomMaterialOutputType.CMOT_FLOAT3, inputs), "", unreal.MaterialProperty.MP_EMISSIVE_COLOR)
    finish(m, name)


def lamp(name="Lamp", opacity=None):
    """A small light on a vehicle, as bright by night as by day. Or, if you can see through it, the blur of a rotor."""
    fresh(name)
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset(name, FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    m.set_editor_property("shading_model", unreal.MaterialShadingModel.MSM_UNLIT)
    lib.connect_material_property(node(m, unreal.MaterialExpressionVectorParameter, parameter_name="Color", default_value=unreal.LinearColor(4, 4, 4, 1)), "", unreal.MaterialProperty.MP_EMISSIVE_COLOR)
    if opacity:
        m.set_editor_property("blend_mode", unreal.BlendMode.BLEND_TRANSLUCENT)
        lib.connect_material_property(node(m, unreal.MaterialExpressionConstant, r=opacity), "", unreal.MaterialProperty.MP_OPACITY)
    finish(m, name)


def foam():
    """White water behind a boat. How much of it there is comes with the points (red)."""
    fresh("Foam")
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset("Foam", FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    m.set_editor_property("shading_model", unreal.MaterialShadingModel.MSM_UNLIT)
    m.set_editor_property("blend_mode", unreal.BlendMode.BLEND_TRANSLUCENT)
    m.set_editor_property("two_sided", True)
    lib.connect_material_property(node(m, unreal.MaterialExpressionVectorParameter, parameter_name="Color", default_value=unreal.LinearColor(0.5, 0.55, 0.58, 1)), "", unreal.MaterialProperty.MP_EMISSIVE_COLOR)
    lib.connect_material_property(code(m, FOAM, unreal.CustomMaterialOutputType.CMOT_FLOAT1, {"P": metres(m, unreal.MaterialExpressionWorldPosition), "V": node(m, unreal.MaterialExpressionVertexColor)}), "", unreal.MaterialProperty.MP_OPACITY)
    finish(m, "Foam")


def heat():
    """Drawn over the finished light, before the picture is sharpened, so that its edges are smoothed as well."""
    fresh("Heat")
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset("Heat", FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    m.set_editor_property("material_domain", unreal.MaterialDomain.MD_POST_PROCESS)
    m.set_editor_property("blendable_location", unreal.BlendableLocation.BL_SCENE_COLOR_BEFORE_DOF)
    t, e = unreal.SceneTextureId, unreal
    inputs = {k: node(m, e.MaterialExpressionSceneTexture, scene_texture_id=v) for k, v in
              {"K": t.PPI_CUSTOM_STENCIL, "X": t.PPI_CUSTOM_DEPTH, "N": t.PPI_WORLD_NORMAL, "B": t.PPI_BASE_COLOR, "Z": t.PPI_SCENE_DEPTH}.items()}
    sun = node(m, e.MaterialExpressionVectorParameter, parameter_name="Sun", default_value=e.LinearColor(0, 0, 1, 0))
    ray, away = node(m, e.MaterialExpressionCameraVectorWS), node(m, e.MaterialExpressionMultiply, const_b=-1.0)
    lib.connect_material_expressions(ray, "", away, "A")
    inputs.update(S=sun, V=away,
                  D=node(m, e.MaterialExpressionScalarParameter, parameter_name="Day", default_value=1.0),
                  F=node(m, e.MaterialExpressionScalarParameter, parameter_name="Fog", default_value=0.0))
    lib.connect_material_property(code(m, HEAT, e.CustomMaterialOutputType.CMOT_FLOAT3, inputs), "", e.MaterialProperty.MP_EMISSIVE_COLOR)
    finish(m, "Heat")


def sensor():
    """The last thing drawn, after the rain."""
    fresh("Sensor")
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset("Sensor", FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    m.set_editor_property("material_domain", unreal.MaterialDomain.MD_POST_PROCESS)
    m.set_editor_property("blendable_location", unreal.BlendableLocation.BL_SCENE_COLOR_AFTER_TONEMAPPING)
    m.set_editor_property("blendable_priority", 10)
    e = unreal
    inputs = {k: node(m, e.MaterialExpressionSceneTexture, scene_texture_id=v) for k, v in {"C": e.SceneTextureId.PPI_POST_PROCESS_INPUT0, "Z": e.SceneTextureId.PPI_SCENE_DEPTH, "K": e.SceneTextureId.PPI_CUSTOM_STENCIL,
              "X": e.SceneTextureId.PPI_CUSTOM_DEPTH, "N": e.SceneTextureId.PPI_WORLD_NORMAL, "B": e.SceneTextureId.PPI_BASE_COLOR}.items()}
    for k, name, value in (("O", "Lens", (0.7, 1.78, 0, 0)), ("M", "Moved", (0, 0, 0, 0)), ("W", "Turned", (0, 0, 0, 0)), ("G", "Grain", (0, 0, 0, 0)), ("Y", "Mode", (0, 0, 0, 0))):
        n = node(m, e.MaterialExpressionVectorParameter, parameter_name=name, default_value=e.LinearColor(*value))
        if k == "O":                                # the plain output of a vector parameter has only three of its numbers
            whole = node(m, e.MaterialExpressionAppendVector)
            assert lib.connect_material_expressions(n, "", whole, "A") and lib.connect_material_expressions(n, "A", whole, "B")
            n = whole
        inputs[k] = n
    ray, away = node(m, e.MaterialExpressionCameraVectorWS), node(m, e.MaterialExpressionMultiply, const_b=-1.0)
    lib.connect_material_expressions(ray, "", away, "A")
    inputs.update(V=away, S=node(m, e.MaterialExpressionVectorParameter, parameter_name="Sun", default_value=e.LinearColor(0, 0, 1, 0)),
                  D=node(m, e.MaterialExpressionScalarParameter, parameter_name="Day", default_value=1.0),
                  F=node(m, e.MaterialExpressionScalarParameter, parameter_name="Fog", default_value=0.0),
                  R=node(m, e.MaterialExpressionScalarParameter, parameter_name="Rolls", default_value=0.0))
    # The heat goes along in the fourth channel, so that one drawing is enough for a picture in colour and one of warmth
    m.set_editor_property("blendable_output_alpha", True)
    both = code(m, SENSOR, e.CustomMaterialOutputType.CMOT_FLOAT4, inputs)
    for out, only in ((e.MaterialProperty.MP_EMISSIVE_COLOR, dict(r=True, g=True, b=True, a=False)), (e.MaterialProperty.MP_OPACITY, dict(r=False, g=False, b=False, a=True))):
        mask = node(m, e.MaterialExpressionComponentMask, **only)
        lib.connect_material_expressions(both, "", mask, "")
        assert lib.connect_material_property(mask, "", out), out
    finish(m, "Sensor")


PANEL = """
float4 c = Texture2DSample(F, FSampler, U);
if (Y > 2.5) {                                 // night vision, as in Develop.cpp
  float l = 1 - pow(1 - pow(saturate(dot(c.rgb, float3(0.3, 0.59, 0.11))), 2.2), pow(2, 1.5 * D));
  l = min(1, pow(l, 0.8) * 1.3);
  float2 o = (U - 0.5) * float2(16.0, 9.0);
  float r = dot(o, o) / 84.25;
  return pow(l * lerp(float3(0.1, 0.95, 0.2), float3(0.7, 1, 0.75), l * l * l) * (1 - 0.75 * smoothstep(0.45, 1.05, r)), 1 / 2.2);
}
return Y > 1.5 ? 1 - c.a : Y > 0.5 ? c.a : c.rgb;
"""


def panel():
    """A picture of a live camera in the window, in a style other than the ordinary one."""
    fresh("Panel")
    m = unreal.AssetToolsHelpers.get_asset_tools().create_asset("Panel", FOLDER, unreal.Material, unreal.MaterialFactoryNew())
    m.set_editor_property("material_domain", unreal.MaterialDomain.MD_UI)
    e = unreal
    film = node(m, e.MaterialExpressionTextureObjectParameter, parameter_name="Film", texture=e.load_asset("/Engine/EngineResources/Black"), sampler_type=e.MaterialSamplerType.SAMPLERTYPE_LINEAR_COLOR)
    inputs = {"F": film, "U": node(m, e.MaterialExpressionTextureCoordinate),
              "Y": node(m, e.MaterialExpressionScalarParameter, parameter_name="Style", default_value=1.0),
              "D": node(m, e.MaterialExpressionScalarParameter, parameter_name="Dark", default_value=0.0)}
    lib.connect_material_property(code(m, PANEL, e.CustomMaterialOutputType.CMOT_FLOAT3, inputs), "", e.MaterialProperty.MP_EMISSIVE_COLOR)
    finish(m, "Panel")


# ----- Trees -----

def add(a, b, k=1.0): return (a[0] + b[0] * k, a[1] + b[1] * k, a[2] + b[2] * k)
def dot(a, b): return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
def cross(a, b): return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
def unit(a):
    n = math.sqrt(dot(a, a)) or 1
    return (a[0] / n, a[1] / n, a[2] / n)


class Shape:
    def __init__(self):
        self.points, self.normals, self.colours, self.corners = [], [], [], []

    def triangle(self, points, normals, colour):
        """Unreal shows it from the side where the corners go clockwise; turned round where needed."""
        a, b, c = points
        if dot(cross(add(b, a, -1), add(c, a, -1)), normals[0]) > 0:
            points, normals = (a, c, b), (normals[0], normals[2], normals[1])
        n = len(self.points)
        self.points += points
        self.normals += normals
        self.colours += [colour] * 3
        self.corners.append((n, n + 1, n + 2))

    def limb(self, a, b, ra, rb, sides=7):
        along = unit(add(b, a, -1))
        x = unit(cross(along, (0, 0, 1) if abs(along[2]) < 0.9 else (1, 0, 0)))
        y = cross(along, x)
        ring = [add(tuple(v * math.cos(i * 2 * math.pi / sides) for v in x), y, math.sin(i * 2 * math.pi / sides)) for i in range(sides)]
        for i in range(sides):
            p, q = ring[i], ring[(i + 1) % sides]
            self.triangle((add(a, p, ra), add(a, q, ra), add(b, q, rb)), (p, q, q), (0.5, 0.5, 0.5, 1))
            self.triangle((add(a, p, ra), add(b, q, rb), add(b, p, rb)), (p, q, p), (0.5, 0.5, 0.5, 1))

    def buffers(self):
        b = unreal.GeometryScriptSimpleMeshBuffers()
        b.set_editor_property("vertices", [unreal.Vector(*p) for p in self.points])
        b.set_editor_property("normals", [unreal.Vector(*p) for p in self.normals])
        b.set_editor_property("uv0", [unreal.Vector2D(p[0] / 100, p[2] / 100) for p in self.points])
        b.set_editor_property("vertex_colors", [unreal.LinearColor(*c) for c in self.colours])
        b.set_editor_property("triangles", [unreal.IntVector(*t) for t in self.corners])
        return b


def tree(seed):
    """A crown of leafy lumps that fills the same egg as the old plain one, on a trunk with a few boughs."""
    r = random.Random(seed)
    leaves, bark = Shape(), Shape()
    middle, high = 0.6 * HEIGHT, 0.4 * HEIGHT
    lumps = []
    for i in range(19):
        # evenly round the egg, a little shaken; the first is its heart
        z = 1 - 2 * (i - 0.5) / 18 if i else 0
        a = i * 2.39996 + r.uniform(-0.4, 0.4)
        w = math.sqrt(max(0, 1 - z * z))
        size = r.uniform(0.33, 0.47) if i else 0.62
        out = (1.0 - size) * r.uniform(0.92, 1.08) if i else 0
        lumps.append(((math.cos(a) * w * out * CROWN, math.sin(a) * w * out * CROWN, middle + z * out * high), size * CROWN, size * high * r.uniform(0.62, 0.8), r.random()))

    def inside(p, but):
        return any(k != but and ((p[0] - c[0]) / s) ** 2 + ((p[1] - c[1]) / s) ** 2 + ((p[2] - c[2]) / h) ** 2 < 0.72 for k, (c, s, h, _) in enumerate(lumps))

    for k, (c, s, h, tint) in enumerate(lumps):
        # A dark core, so that the sky doesn't shine through everywhere
        rows, sides = 5, 8
        def core(i, j):
            t, a = math.pi * i / rows, 2 * math.pi * j / sides
            n = (math.sin(t) * math.cos(a), math.sin(t) * math.sin(a), math.cos(t))
            return (c[0] + n[0] * s * 0.8, c[1] + n[1] * s * 0.8, c[2] + n[2] * h * 0.8), n
        for i in range(rows):
            for j in range(sides):
                (p, n), (q, m), (u, o), (v, w) = core(i, j), core(i, j + 1), core(i + 1, j + 1), core(i + 1, j)
                if i:
                    leaves.triangle((p, q, u), (n, m, o), (tint, 0.12, 0, 1))
                if i < rows - 1:
                    leaves.triangle((p, u, v), (n, o, w), (tint, 0.12, 0, 1))
        for _ in range(int(150 * (s / CROWN / 0.4) ** 2)):
            z, a = r.uniform(-0.85, 1), r.uniform(0, 2 * math.pi)
            w = math.sqrt(1 - z * z)
            n = (w * math.cos(a), w * math.sin(a), z)
            depth = r.uniform(0.84, 1.06)
            p = (c[0] + n[0] * s * depth, c[1] + n[1] * s * depth, c[2] + n[2] * h * depth)
            if inside(p, k):
                continue
            # A spray of four leaves (each as big as a small bunch), lying roughly on the lump and lit as part of the crown
            whole = unit((p[0] / CROWN, p[1] / CROWN, (p[2] - middle) / high))
            face = unit(add(unit(add(n, whole, 0.8)), (r.gauss(0, 0.35), r.gauss(0, 0.35), r.gauss(0, 0.35))))
            x = unit(cross(face, (r.gauss(0, 1), r.gauss(0, 1), r.gauss(0, 1))))
            y = cross(face, x)
            light = max(0.15, min(1, 0.45 + 0.4 * whole[2] + 0.9 * (depth - 0.92) + r.uniform(-0.14, 0.14)))
            colour = (min(1, max(0, 0.6 * tint + 0.4 * r.random())), light, 0, 1)
            for leaf in range(4):
                t = leaf * math.pi / 2 + r.uniform(-0.5, 0.5)
                d = add(tuple(v * math.cos(t) for v in x), y, math.sin(t))
                e = cross(face, d)
                long, wide = r.uniform(26, 42), r.uniform(9, 14)
                tip = add(add(p, d, long), face, r.uniform(-12, 4))
                leaves.triangle((add(p, d, 2), add(add(p, d, long * 0.45), e, wide), tip), (face,) * 3, colour)
                leaves.triangle((add(p, d, 2), tip, add(add(p, d, long * 0.45), e, -wide)), (face,) * 3, colour)
    top = (r.uniform(-20, 20), r.uniform(-20, 20), middle)
    bark.limb((0, 0, -60), (0, 0, 60), 30, 21, 9)
    bark.limb((0, 0, 60), top, 21, 9, 9)
    for c, s, h, _ in lumps[1:]:
        if c[2] < middle + 0.35 * high:
            start = tuple(v * r.uniform(0.35, 0.8) for v in top)
            bark.limb(start, c, 7, 3, 5)
    return leaves, bark


def save_tree(number, materials):
    leaves, bark = tree(100 + number)
    mesh = unreal.new_object(unreal.DynamicMesh)
    for i, shape in enumerate((leaves, bark)):
        unreal.GeometryScript_MeshEdits.append_buffers_to_mesh(mesh, shape.buffers(), i)
    path = fresh("Tree%d" % number)
    o = unreal.GeometryScriptCreateNewStaticMeshAssetOptions()
    nanite = unreal.MeshNaniteSettings()
    nanite.set_editor_property("enabled", True)
    # What a line from a camera hits (ACompanion::TakeScan) is the tree as it is drawn, every leaf of it
    nanite.set_editor_property("fallback_target", unreal.NaniteFallbackTarget.PERCENT_TRIANGLES)
    nanite.set_editor_property("fallback_percent_triangles", 1.0)
    nanite.set_editor_property("shape_preservation", unreal.NaniteShapePreservation.PRESERVE_AREA)
    for k, v in {"enable_recompute_normals": False, "enable_recompute_tangents": False, "enable_nanite": True, "nanite_settings": nanite, "enable_collision": False}.items():
        o.set_editor_property(k, v)
    made = unreal.GeometryScript_NewAssetUtils.create_new_static_mesh_asset_from_mesh(mesh, path, o)
    asset = unreal.EditorAssetLibrary.load_asset(path)
    asset.set_editor_property("static_materials", [unreal.StaticMaterial(material_interface=m, material_slot_name=n) for m, n in zip(materials, ("Leaves", "Bark"))])
    body = asset.get_editor_property("body_setup")
    body.set_editor_property("collision_trace_flag", unreal.CollisionTraceFlag.CTF_USE_COMPLEX_AS_SIMPLE)
    body.set_editor_property("double_sided_geometry", True)
    unreal.EditorAssetLibrary.save_asset(path, only_if_is_dirty=False)
    unreal.log("LOOK tree %d: %d triangles, %s" % (number, len(leaves.corners) + len(bark.corners), asset.get_bounding_box()))


U = unreal.MaterialUsage
both = (U.MATUSAGE_INSTANCED_STATIC_MESHES, U.MATUSAGE_NANITE)
ALL = {
    "Ground": lambda: material("Ground", GROUND, "V"),
    "Road": lambda: material("Road", ROAD),
    "Track": lambda: material("Track", TRACK),
    "Water": lambda: material("Water", WATER),
    "Wall": lambda: material("Wall", WALL, "VU"),
    "Roof": lambda: material("Roof", ROOF, "VU"),
    "Lamp": lamp,
    "Rotor": lambda: lamp("Rotor", 0.3),
    "Foam": foam,
    "Heat": heat,
    "Sensor": sensor,
    "Panel": panel,
    "Leaves": lambda: material("Leaves", LEAVES, "VR", both, two_sided=True, shading_model=unreal.MaterialShadingModel.MSM_TWO_SIDED_FOLIAGE),
    "Bark": lambda: material("Bark", BARK, "", both),
    "Clouds": lambda: weather("Clouds", CLOUDS, {"S": (unreal.MaterialExpressionSkyAtmosphereViewLuminance, {}), "D": (unreal.MaterialExpressionSkyAtmosphereLightDiskLuminance, {})},
                              shading_model=unreal.MaterialShadingModel.MSM_UNLIT, two_sided=True, is_sky=True),
    "Rain": lambda: weather("Rain", RAIN, {"C": (unreal.MaterialExpressionSceneTexture, {"scene_texture_id": unreal.SceneTextureId.PPI_POST_PROCESS_INPUT0})},
                            material_domain=unreal.MaterialDomain.MD_POST_PROCESS, blendable_location=unreal.BlendableLocation.BL_SCENE_COLOR_AFTER_TONEMAPPING),
}
wanted = os.environ.get("LOOK", ",".join(list(ALL) + ["Trees"])).split(",")
made = {name: ALL[name]() for name in wanted if name != "Trees"}
if "Trees" in wanted:
    for k in range(KINDS):
        save_tree(k, (made["Leaves"], made["Bark"]))
unreal.log("LOOK done: " + ", ".join(wanted))
