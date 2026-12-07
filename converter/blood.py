"""CS2's blood when a player is hit (particles/blood_impact/), for the mod's blood (client BloodFx): each damage tier's
particle system read from the user's install and flattened to the parts the mod draws, in fx/blood.json, with their
textures in textures/fx/blood/ (one atlas per texture, colour gradient and sequences: each sheet frame in an equal cell,
centred, at its own resolution up to CELL_MAX).

The mod doesn't run CS2's particle system; it rebuilds each child system from the numbers that matter: how many, how
long they live, their size and how it grows, their colour and alpha, how fast they leave and which way (in the hit's
own frame: x along the bullet, y left, z up), gravity, drag, spin, the fades. Each of a system's renderers is a layer
drawn on the same particle (CS2 draws a spray as its blood sheet, a mist core and a wisp at once): its texture with the
renderer's 1D colour gradient baked in (CS2 looks each texel up in it), its radius scale, and CS2's alpha remap
(SourceAlphaValueToMapToZero: the spray erodes into droplets, more the further the shooter is). The flipbook runs on
the system's own age curve (ANIMATION_TYPE_MANUAL_FRAMES). A trail is CS2's streak: from where the drop was born
(its tail point, field 17, starts at its own position and sinks with age) to where it is, up to the renderer's maximum
length. Every renderer fades out as it fills the screen, and a sprite is clamped to its largest share of it (CS2's
start and end fade sizes and max size, as shares of the screen).
A projected child (CS2's ground decals: its blood sprays) is left by each drop of its parent trail when it dies, on the
ground under it, its own CS2 material at its own size, turned away from the shooter, for its own life.

What the game code decides is the mod's: which tier for which hit, and the control points' frames. Every part leaves
along the bullet, away from the shooter, as CS2's blood does on screen (the user's call, 2026-10-20: blood came back at
the shooter when control point 2's frame was read as the wound's): a part whose speed along x is negative on average
(in its own control point's frame) is mirrored (see mirror()).

usage (dev): uv run --with pillow --with numpy python converter/blood.py --cs2 <CS2 folder> --out <assets folder>
"""
import hashlib
import json
import math
from pathlib import Path

import kv3

TIERS = {
    "low": "particles/blood_impact/blood_impact_low.vpcf",
    "med": "particles/blood_impact/blood_impact_med.vpcf",
    "high": "particles/blood_impact/blood_impact_high.vpcf",
    "headshot": "particles/blood_impact/blood_impact_headshot.vpcf",
}
# children that aren't the blood itself: a white flash for teammates (friendly fire), sprays thrown at the screen of the
# player who was hit (the mod's first person has its own)
SKIP = ("friendly_flash", "spray_screen", "lp_", "localplayer")
CELL_MAX = 256     # atlas cell (pixels) at most; a sheet whose frames are smaller keeps their size
MAX_FRAMES = 16    # frames kept per sequence (evenly picked; the mod crossfades between them)


def _num(v, default=None):
    """(min, max) of a float input: a literal, a uniform / biased random, or a detail-level value; else default."""
    if isinstance(v, (int, float)):
        return (float(v), float(v))
    if not isinstance(v, dict):
        return default
    t = v.get("m_nType", "")
    if t == "PF_TYPE_PARTICLE_DETAIL_LEVEL" and "m_flLOD3" in v:
        # by the detail level: the highest's
        x = float(v["m_flLOD3"])
        return (x, x)
    if t in ("PF_TYPE_LITERAL", "PF_TYPE_PARTICLE_DETAIL_LEVEL"):
        x = float(v.get("m_flLiteralValue", 0.0))
        return (x, x)
    if t in ("PF_TYPE_RANDOM_UNIFORM", "PF_TYPE_RANDOM_BIASED"):
        a, b = float(v.get("m_flRandomMin", 0.0)), float(v.get("m_flRandomMax", 1.0))
        return (min(a, b), max(a, b))
    return default


def _f(v, default=0.0):
    """A plain number, or a float input's lower value (see _num)."""
    r = _num(v)
    return r[0] if r is not None else float(default)


def _vec(v, default=(0.0, 0.0, 0.0)):
    if isinstance(v, (list, tuple)) and len(v) >= 3:
        return [float(x) for x in v[:3]]
    if isinstance(v, dict) and v.get("m_nType") == "PVEC_TYPE_LITERAL":
        return [float(x) for x in v.get("m_vLiteralValue", default)[:3]]
    return list(default)


def _init_float(d, field):
    """The (min, max) an InitFloat initializer sets `field` to (CS2's particle fields: 1 lifetime, 3 radius, 7 alpha)."""
    for i in d.get("m_Initializers", []):
        if i.get("_class") == "C_INIT_InitFloat" and i.get("m_nOutputField", 3) == field \
                and i.get("m_nSetMethod", "PARTICLE_SET_REPLACE_VALUE") == "PARTICLE_SET_REPLACE_VALUE":
            r = _num(i.get("m_InputValue"))
            if r is not None:
                return r
    return None


def _first(d, part, cls):
    for x in d.get(part, []):
        if x.get("_class") == cls:
            return x
    return None


def _curve(d):
    """The flipbook's age curve (C_OP_SetFloat on the animation frame, field 38, a curve of normalized age): [[x, y]...]."""
    for o in d.get("m_Operators", []):
        iv = o.get("m_InputValue")
        if o.get("_class") == "C_OP_SetFloat" and o.get("m_nOutputField") == 38 and isinstance(iv, dict) and iv.get("m_Curve"):
            pts = [[round(float(p.get("x", 0)), 4), round(float(p.get("y", 0)), 4)] for p in iv["m_Curve"].get("m_spline", [])]
            if len(pts) >= 2:
                return pts
    return None


def _gradient(r):
    """A renderer's 1D colour lookup (stops: [[position, [r, g, b]], ...]) or None."""
    for t in r.get("m_vecTexturesInput", []):
        if t.get("m_nTextureType") == "SPRITECARD_TEXTURE_1D_COLOR_LOOKUP" and t.get("m_Gradient"):
            stops = [[float(s.get("m_flPosition", 0.0)), [int(c) for c in s.get("m_Color", [255, 255, 255])[:3]]]
                     for s in t["m_Gradient"].get("m_Stops", [])]
            if stops:
                return sorted(stops)
    return None


def _erosion(r):
    """CS2's alpha remap low end (SourceAlphaValueToMapToZero): "cp4" (the shooter's distance sets it, see convert), a
    number, or 0. In fx/blood.json: the number, or by distance [from, to (CS units), erosion there, erosion here]."""
    v = r.get("m_flSourceAlphaValueToMapToZero")
    if isinstance(v, dict) and v.get("m_nType") == "PF_TYPE_CONTROL_POINT_COMPONENT":
        return "cp4" if v.get("m_nControlPoint") == 4 else float(v.get("m_flLiteralValue", 0.0))
    return _f(v, 0.0)


def part(d, name):
    """One child system as a part, or None if it draws nothing the mod can."""
    rends = d.get("m_Renderers") or []
    if not rends:
        return None
    rc = rends[0].get("_class", "")
    kind = {"C_OP_RenderSprites": "sprites", "C_OP_RenderTrails": "trails", "C_OP_RenderProjected": "decal"}.get(rc)
    if kind is None:
        return None
    em = _first(d, "m_Emitters", "C_OP_InstantaneousEmitter")
    count = _num(em.get("m_nParticlesToEmit"), (1.0, 1.0)) if em else (1.0, 1.0)
    p = {"name": name, "kind": kind, "count": [round(count[0]), round(count[1])]}
    if kind == "decal":
        # its material (decals.py bakes it under the material's name), size, life and fades, and how it's turned: from
        # the shooter (C_INIT_Orient2DRelToCP on control point 1) by an offset, give or take a random spin
        mats = rends[0].get("m_vecProjectedMaterials") or []
        p["material"] = Path(str(mats[0].get("m_hMaterial", ""))).stem if mats else ""
        p["radius"] = list(_init_float(d, 3) or (8.0, 8.0))
        p["life"] = list(_init_float(d, 1) or (5.0, 5.0))
        fin = _first(d, "m_Operators", "C_OP_FadeIn")
        p["fadeIn"] = [_f(fin.get("m_flFadeInTimeMin", 0.0)), _f(fin.get("m_flFadeInTimeMax", fin.get("m_flFadeInTimeMin", 0.0)))] if fin else [0.0, 0.0]
        out = _first(d, "m_Operators", "C_OP_FadeOutSimple")
        p["fadeOut"] = _f(out.get("m_flFadeOutTime", 0.25), 0.25) if out else 0.0
        orient = _first(d, "m_Initializers", "C_INIT_Orient2DRelToCP")
        p["turn"] = _f(orient.get("m_flRotOffset", 0.0)) if orient else 0.0
        p["spin"] = [0.0, 0.0]
        for i in d.get("m_Initializers", []):
            if i.get("_class") == "C_INIT_InitFloat" and i.get("m_nOutputField") == 4:
                p["spin"] = list(_num(i.get("m_InputValue"), (0.0, 0.0)))
        return p
    layers = []
    for r in rends:
        if r.get("_class") != rc or r.get("m_bOnlyRenderInEffectsBloomPass"):
            continue  # (a bloom-only pass: the mod has no bloom)
        tex = [t.get("m_hTexture") for t in r.get("m_vecTexturesInput", []) if t.get("m_hTexture") and not t.get("m_nTextureType")]
        if not tex:
            continue
        layers.append({"texture": tex[0], "gradient": _gradient(r), "radiusScale": (_num(r.get("m_flRadiusScale"), (1.0, 1.0)))[0],
                       "erosion": _erosion(r), "erosionOne": _f(r.get("m_flSourceAlphaValueToMapToOne", 1.0), 1.0),
                       "overbright": _f(r.get("m_flOverbrightFactor", 1.0), 1.0), "blend": r.get("m_nOutputBlendMode", ""),
                       "animRate": _f(r.get("m_flAnimationRate", 1.0), 1.0),
                       "manual": r.get("m_nAnimationType") == "ANIMATION_TYPE_MANUAL_FRAMES",
                       # each sheet frame cropped to what's drawn in it, filling the particle (CS2's crop override)
                       "crop": r.get("m_nCropTextureOverride") == "PARTICLE_SEQUENCE_CROP_OVERRIDE_FORCE_ON",
                       # its share of the screen where it starts and ends fading out, and the most it may fill (sprites)
                       "screenFade": [_f(r["m_flStartFadeSize"]), _f(r.get("m_flEndFadeSize", r["m_flStartFadeSize"]))]
                       if "m_flStartFadeSize" in r else None,
                       "maxSize": _f(r["m_flMaxSize"]) if "m_flMaxSize" in r else None})
    if not layers:
        return None
    p["layers"] = layers
    seq = _first(d, "m_Initializers", "C_INIT_RandomSequence")
    p["sequences"] = [int(_f(seq.get("m_nSequenceMin", 0))), int(_f(seq.get("m_nSequenceMax", 0)))] if seq else [0, 0]
    p["frames"] = _curve(d)
    p["life"] = list(_init_float(d, 1) or (0.5, 0.5))
    p["radius"] = list(_init_float(d, 3) or (5.0, 5.0))
    p["alpha"] = list(_init_float(d, 7) or (1.0, 1.0))
    col = _first(d, "m_Initializers", "C_INIT_RandomColor")
    p["color"] = [list(col.get("m_ColorMin", [255, 255, 255]))[:3], list(col.get("m_ColorMax", col.get("m_ColorMin", [255, 255, 255])))[:3]] \
        if col and "m_ColorMin" in col else [[92, 0, 0], [92, 0, 0]]
    p["color"] = [[int(c or 0) for c in x] for x in p["color"]]
    # leaving: a speed out from the centre in any direction, a speed in the hit's own frame, noise on top, an offset
    sph = _first(d, "m_Initializers", "C_INIT_CreateWithinSphereTransform") or _first(d, "m_Initializers", "C_INIT_CreateWithinSphere")
    p["spread"] = [_f(sph.get("m_fRadiusMin", 0.0)), _f(sph.get("m_fRadiusMax", 0.0))] if sph else [0.0, 0.0]
    p["speed"] = [(_num(sph.get("m_fSpeedMin"), (0.0, 0.0)) if sph else (0.0, 0.0))[0], (_num(sph.get("m_fSpeedMax"), (0.0, 0.0)) if sph else (0.0, 0.0))[1]]
    local = [_vec(sph.get("m_LocalCoordinateSystemSpeedMin")) if sph else [0, 0, 0], _vec(sph.get("m_LocalCoordinateSystemSpeedMax")) if sph else [0, 0, 0]]
    noise = _first(d, "m_Initializers", "C_INIT_InitialVelocityNoise")
    noise = [_vec(noise.get("m_vecOutputMin")), _vec(noise.get("m_vecOutputMax"))] if noise else [[0, 0, 0], [0, 0, 0]]
    off = _first(d, "m_Initializers", "C_INIT_PositionOffset")
    offset = [_vec(off.get("m_OffsetMin")), _vec(off.get("m_OffsetMax"))] if off else [[0, 0, 0], [0, 0, 0]]
    p["local"], p["noise"], p["offset"] = local, noise, offset
    # which control point's frame it's placed in (see the module notes; convert() mirrors control point 2's)
    ti = (sph or {}).get("m_TransformInput")
    p["frame"] = int(ti.get("m_nControlPoint", 0) or 0) if isinstance(ti, dict) else 0
    vcp = _first(d, "m_Initializers", "C_INIT_VelocityFromCP")
    p["inherit"] = _f(vcp.get("m_flVelocityScale", 1.0), 1.0) if vcp else 0.0
    mv = _first(d, "m_Operators", "C_OP_BasicMovement")
    p["gravity"] = _vec(mv.get("m_Gravity"))[2] if mv else 0.0
    p["drag"] = _f(mv.get("m_fDrag", 0.0)) if mv else 0.0
    spin = _first(d, "m_Operators", "C_OP_Spin")
    p["spin"] = _f(spin.get("m_nSpinRateDegrees", 0)) if spin else 0.0
    fade = _first(d, "m_Operators", "C_OP_FadeOut")
    simple = _first(d, "m_Operators", "C_OP_FadeOutSimple")
    p["fadeOut"] = [_f(fade.get("m_flFadeOutTimeMin", 0.25), 0.25), _f(fade.get("m_flFadeOutTimeMax", fade.get("m_flFadeOutTimeMin", 0.25)), 0.25)] \
        if fade else [_f(simple.get("m_flFadeOutTime", 0.25), 0.25)] * 2 if simple else [0.25, 0.25]
    p["fadeProportional"] = bool(fade.get("m_bProportional", True)) if fade else True
    fin = _first(d, "m_Operators", "C_OP_FadeIn")
    p["fadeIn"] = _f(fin.get("m_flFadeInTimeMax", fin.get("m_flFadeInTimeMin", 0.0))) if fin else 0.0
    grow = _first(d, "m_Operators", "C_OP_InterpolateRadius")
    p["grow"] = [_f(grow.get("m_flStartScale", 1.0), 1.0), _f(grow.get("m_flEndScale", 1.0), 1.0), _f(grow.get("m_flBias", 0.5), 0.5)] if grow else [1.0, 1.0, 0.5]
    # over which share of its life it grows
    p["growTime"] = [_f(grow.get("m_flStartTime", 0.0), 0.0), _f(grow.get("m_flEndTime", 1.0), 1.0)] if grow else [0.0, 1.0]
    if kind == "trails":
        p["maxLength"] = _f(rends[0].get("m_flMaxLength", 2000.0), 2000.0)
        p["forwardShift"] = _f(rends[0].get("m_flForwardShift", 0.0))
        # its tail point sinks this far (CS units, down) over its life (C_OP_SetVec on field 17, added to its start)
        p["tailDrop"] = 0.0
        for o in d.get("m_Operators", []):
            iv = o.get("m_InputValue") or {}
            if o.get("_class") == "C_OP_SetVec" and o.get("m_nOutputField") == 17 and isinstance(iv, dict):
                spline = (iv.get("m_FloatComponentZ") or {}).get("m_Curve", {}).get("m_spline", [])
                if spline:
                    p["tailDrop"] = float(spline[-1].get("y", 0.0))
    return p


def mirror(p):
    """A part's motion and offset mirrored front to back (x), into the mod's frame (see the module notes)."""
    for k in ("local", "noise", "offset"):
        lo, hi = p[k]
        lo[0], hi[0] = -hi[0], -lo[0]


def walk(load, path, out, depth=0, seen=None, parent=None):
    """The system at `path` and its children (recursively), as parts in `out` (a decal names the part that leaves it)."""
    seen = seen if seen is not None else set()
    if path in seen or depth > 4:
        return
    seen.add(path)
    d = load(path)
    if d is None:
        return
    name = Path(path).stem
    if not any(s in name for s in SKIP):
        p = part(d, name)
        if p is not None:
            if p["kind"] == "decal" and parent:
                p["parent"] = parent
            out.append(p)
    for c in d.get("m_Children", []):
        ref = str(c.get("m_ChildRef", ""))
        if ref.endswith(".vpcf") and not c.get("m_bDisableChild", False):
            # (a child already walked for another parent in this tier, as med_ground_decalaltb is, is left once)
            walk(load, ref, out, depth + 1, seen, name)


def _lookup(stops):
    """A 256-entry colour table (0..1) from gradient stops: linear between them, flat past the ends."""
    import numpy as np
    xs = np.linspace(0.0, 1.0, 256)
    pos = [s[0] for s in stops]
    return np.stack([np.interp(xs, pos, [s[1][k] for s in stops]) for k in range(3)], -1).astype(np.float32) / 255.0


def sheet_frame(path):
    """A sprite sheet's frame as Source 2 Viewer exports it, RGBA, cropped to what's drawn in it (a sequence frame:
    `_seqN` in its name): 20 exported each frame so, 21 pads it out to its sheet cell (a 66x71 flame in 185x185),
    which drew the flashes, smoke and blood smaller than they were measured."""
    from PIL import Image
    im = Image.open(path).convert("RGBA")
    box = im.getchannel("A").getbbox() if "_seq" in Path(path).stem else None
    return im.crop(box) if box else im


def atlas(png_frames, dst, stops, erosion, crop=False):
    """Frames into one atlas of equal cells, the colour gradient and the erosion baked in; its grid. Each frame is fitted
    and centred, or with `crop` stretched over its whole cell (VRF exports a frame cropped to what's drawn in it: CS2
    shows it so over the whole particle when its renderer crops, so a streak's drip fills the streak)."""
    import numpy as np
    from PIL import Image
    ims = [sheet_frame(f) for f in png_frames]
    big = max(max(im.width, im.height) for im in ims)
    cell = min(CELL_MAX, 1 << max(4, math.ceil(math.log2(big))))
    cols = max(1, math.ceil(math.sqrt(len(ims))))
    rows = math.ceil(len(ims) / cols)
    sheet = Image.new("RGBA", (cols * cell, rows * cell), (0, 0, 0, 0))
    table = _lookup(stops) if stops else None
    for i, im in enumerate(ims):
        if crop:
            im = im.resize((cell, cell), Image.LANCZOS)
        k = min(1.0, cell / max(im.width, im.height))
        if k < 1.0:
            im = im.resize((max(1, round(im.width * k)), max(1, round(im.height * k))), Image.LANCZOS)
        if table is not None or erosion > 0:
            a = np.asarray(im).astype(np.float32) / 255.0
            rgb, alpha = a[..., :3], a[..., 3:4]
            if table is not None:
                # CS2's 1D colour lookup: each texel's brightness picks its colour off the gradient
                lum = np.clip(rgb @ np.array([0.299, 0.587, 0.114], np.float32), 0.0, 1.0)
                rgb = table[(lum * 255).round().astype(int)]
            if erosion > 0:
                # CS2's alpha remap: what's below `erosion` is gone, the rest stretched back to full
                alpha = np.clip((alpha - erosion) / (1.0 - erosion), 0.0, 1.0)
            im = Image.fromarray((np.concatenate([rgb, alpha], -1) * 255).round().astype(np.uint8), "RGBA")
        sheet.paste(im, ((i % cols) * cell + (cell - im.width) // 2, (i // cols) * cell + (cell - im.height) // 2), im)
    dst.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(dst, optimize=True)
    # smooth, not pixel-art (the mod also mipmaps it); each frame keeps to its cell
    dst.with_name(dst.name + ".mcmeta").write_text(json.dumps({"texture": {"blur": True, "clamp": True}}), encoding="utf-8")
    return cols, rows


def convert(cs2, assets, log):
    """fx/blood.json and the textures, from CS2's blood impact systems."""
    def load(path):
        root = cs2.export(path + "_c", "fx")
        f = root / path
        return kv3.loads(f.read_text(encoding="utf-8", errors="replace")) if f.exists() else None

    tiers = {}
    for tier, path in TIERS.items():
        parts = []
        walk(load, path, parts)
        # control point 4: the shooter's distance (CS units, from the hit) as an erosion (the spray thins further off)
        root = load(path) or {}
        dist = [o for o in root.get("m_PreEmissionOperators", []) + root.get("m_Operators", [])
                if o.get("_class") == "C_OP_DistanceBetweenCPsToCP" and o.get("m_nOutputCP") == 4]
        cp4 = [float(dist[0].get(k, 0.0)) for k in ("m_flInputMin", "m_flInputMax", "m_flOutputMin", "m_flOutputMax")] if dist else None
        for p in parts:
            for l in p.get("layers", []):
                if l["erosion"] == "cp4":
                    l["erosion"] = cp4 or 0.0
            if "local" in p:
                p.pop("frame")
                if sum(p["local"][0][:1] + p["local"][1][:1] + p["noise"][0][:1] + p["noise"][1][:1]) < 0:
                    mirror(p)
        tiers[tier] = parts
    layers = [(p, l) for parts in tiers.values() for p in parts for l in p.get("layers", [])]
    textures = sorted({l["texture"] for _, l in layers})
    root = cs2.export(",".join(t + "_c" for t in textures), "bloodtex")
    frames_of = {}
    for t in textures:
        stem = Path(t).stem
        seqs = {}
        for f in sorted((root / Path(t).parent).glob(stem + "*.png")):
            rest = f.stem[len(stem):]
            if rest.startswith("_seq"):
                s, _, fr = rest[4:].partition("_")
                if s.isdigit():
                    seqs.setdefault(int(s), []).append((int(fr) if fr.isdigit() else 0, f))
            elif rest == "":
                seqs.setdefault(0, []).append((0, f))
        frames_of[t] = seqs
    out_dir = assets / "textures" / "fx" / "blood"
    if out_dir.exists():
        for f in out_dir.glob("*.png*"):
            f.unlink()  # an older conversion's atlases
    sheets = {}
    for p, l in layers:
        seqs = frames_of.get(l["texture"])
        if not seqs:
            log(f"  ! no blood texture {l['texture']}")
            continue
        lo, hi = p["sequences"][0], max(p["sequences"])
        used = [s for s in sorted(seqs) if lo <= s <= hi] or sorted(seqs)[:1]
        # the atlas carries the erosion at its least (by distance: the nearest shooter's), the mod erodes on from there
        base = l["erosion"][2] if isinstance(l["erosion"], list) else l["erosion"]
        key = json.dumps([l["texture"], l["gradient"], used, base, l["crop"]])
        if key not in sheets:
            frames, table = [], {}
            for s in used:
                fs = [f for _, f in sorted(seqs[s])]
                if len(fs) > MAX_FRAMES:
                    fs = [fs[round(i * (len(fs) - 1) / (MAX_FRAMES - 1))] for i in range(MAX_FRAMES)]
                table[s] = list(range(len(frames), len(frames) + len(fs)))
                frames += fs
            name = Path(l["texture"]).stem + "_" + hashlib.sha1(key.encode()).hexdigest()[:8]
            cols, rows = atlas(frames, out_dir / (name + ".png"), l["gradient"], base, l["crop"])
            sheets[key] = {"texture": f"countercraft:textures/fx/blood/{name}.png", "cols": cols, "rows": rows, "sequences": table}
        l["sheet"] = sheets[key]
        l["tinted"] = l["gradient"] is None  # no gradient: the particle's own colour tints it
    for _, l in layers:
        l.pop("texture", None)
        l.pop("gradient", None)
    for parts in tiers.values():
        for p in parts:
            if "layers" in p:
                p["layers"] = [l for l in p["layers"] if "sheet" in l]
        parts[:] = [p for p in parts if p["kind"] == "decal" or p.get("layers")]
    out = assets / "fx" / "blood.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(tiers, indent=1), encoding="utf-8")
    log(f"blood: {sum(len(v) for v in tiers.values())} parts in {len(tiers)} tiers, {len(sheets)} atlases")


if __name__ == "__main__":
    import argparse
    import sys
    sys.path.insert(0, str(Path(__file__).parent))
    import convert as conv
    ap = argparse.ArgumentParser()
    ap.add_argument("--cs2", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--cache", type=Path, default=Path(__file__).resolve().parent.parent / "cs2-extract" / "cache")
    a = ap.parse_args()
    convert(conv.Cs2(a.cs2, a.cache), a.out, print)
