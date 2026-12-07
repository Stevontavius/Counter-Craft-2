"""CS2's bullet holes for the mod's Bullet Holes option: each impact decal group CS2 picks a surface's hole from
(scripts/decalgroups.vdata: the materials and their weights), baked into plain decals Minecraft can draw, listed in
decals.json ({group: [{texture, weight}]}).

CS2 draws them as projected decals with normal, height and ambient-occlusion maps (csgo_projected_decals) or, for wood,
as a modulate decal (csgo_decalmodulate: the surface times twice the colour). Minecraft has neither, so each becomes an
alpha-blended texture: colour x ambient occlusion with the colour's alpha; a modulate decal keeps only its darkening,
as black at alpha 1 - 2 x its brightness (its few lighter texels, which would brighten, are dropped).
"""
import hashlib
import json
from pathlib import Path

import numpy as np
from PIL import Image

import kv3

# CS2's impact decal groups the mod uses (decals.json keys: the name after "Impact.", lower case)
GROUPS = ("Concrete", "Tile", "Dirt", "Upholstery", "Rubber", "Asphalt", "Plastic", "Metal", "Wood", "Glass", "Sand", "Grass",
          "Sheetrock", "Plaster", "Rock", "Brick", "Mud", "Snow")
MAX_SIZE = 128
# CS2's blood decals (the mod's blood: a hit player's blood where it lands and on the wall behind), by how hard the hit was
BLOOD = ("Blood", "Bloodlvl2", "Bloodlvl3", "Bloodlvl4")
BLOOD_SIZE = 256
# CS2 draws its blood as a wet, raised projected decal (csgo_projected_decals: normal map, bump strength, roughness 0.15,
# metalness 0.6). Minecraft has no normal-mapped decals, so that relief is baked in: lit from a fixed light above and to
# one side, with the wet highlight where the bumps face it (APPROXIMATION: the light doesn't move).
LIGHT = (-0.35, 0.45, 0.82)
# CS2's knife scuffs (no decal group: the knife's impact effect places them): decals.json "knife"
KNIFE = ("materials/decals/knife_scuff/knife_scuff_1_color_psd_5873ace.vtex", "materials/decals/knife_scuff/knife_scuff_2_color_psd_39b186b1.vtex")
# the AWP's lingering smoke trail (weapon_tracers_rifle_wisp's rope texture): straight alpha, for blending
WISP = "materials/particle/smoke_wisp_breakup_01/smoke_wisp_breakup_01_tile.vtex"


def _docs(text):
    """Every KV3 document in a VRF `-b DATA` dump (of one file or many)."""
    out = []
    for chunk in text.split("<!-- kv3")[1:]:
        body = chunk[chunk.index("-->") + 3:]
        end = body.rfind("\n}")
        try:
            out.append(kv3.loads(body[:end + 2]))
        except (ValueError, AssertionError, IndexError):
            pass
    return out


def _export(cs2, paths, log):
    """The textures as PNGs in the cache (VRF keeps their VPK paths); one call for all of them."""
    out = cs2.cache / "decals"
    key = hashlib.sha1(",".join(sorted(paths)).encode()).hexdigest()[:16]
    marker = out / (".done-" + key)
    if not marker.exists():
        out.mkdir(parents=True, exist_ok=True)
        cs2._run("-o", str(out), "-d", "-f", ",".join(sorted(paths)) + ",__never__/")
        marker.touch()
    return out


def _png(root, vtex):
    p = root / Path(vtex).with_suffix(".png")
    return p if p.exists() else None


def _bake(color, ao, modulate):
    c = np.asarray(Image.open(color).convert("RGBA")).astype(np.float32) / 255.0
    if modulate:
        luma = c[..., :3] @ np.array([0.299, 0.587, 0.114], np.float32)
        a = np.clip(1.0 - 2.0 * luma, 0.0, 1.0) * c[..., 3]
        rgb = np.zeros_like(c[..., :3])
    else:
        rgb = c[..., :3]
        a = c[..., 3]
        if ao is not None:
            # (CS2 keeps it in the red channel alone: a grey conversion would darken it to a third)
            o = Image.open(ao).convert("RGBA").getchannel("R").resize((c.shape[1], c.shape[0]), Image.LANCZOS)
            rgb = rgb * (np.asarray(o).astype(np.float32) / 255.0)[..., None]
    # scaled down premultiplied (no dark fringe from the transparent texels' colour)
    size = (min(MAX_SIZE, c.shape[1]), min(MAX_SIZE, c.shape[0]))
    pm = np.concatenate([rgb * a[..., None], a[..., None]], -1)
    pm = np.stack([np.asarray(Image.fromarray(pm[..., k], "F").resize(size, Image.LANCZOS)) for k in range(4)], -1).clip(0, 1)
    alpha = pm[..., 3:4]
    rgb = np.where(alpha > 1e-4, pm[..., :3] / np.maximum(alpha, 1e-4), 0.0).clip(0, 1)
    return Image.fromarray((np.concatenate([rgb, alpha], -1) * 255).round().astype(np.uint8), "RGBA")


def _bake_blood(color, ao, normal, bump, roughness, metalness):
    """CS2's blood decal with its relief baked in (see LIGHT): albedo x AO x diffuse, plus its specular highlight."""
    c = np.asarray(Image.open(color).convert("RGBA")).astype(np.float32) / 255.0
    size = (min(BLOOD_SIZE, c.shape[1]), min(BLOOD_SIZE, c.shape[0]))
    rgb, a = c[..., :3], c[..., 3]
    if normal is not None:
        n = np.asarray(Image.open(normal).convert("RGB").resize((c.shape[1], c.shape[0]), Image.LANCZOS)).astype(np.float32) / 127.5 - 1.0
        # (x1.4: its normal maps are blurred, "_normal_blr", and at CS2's 1.5 the relief barely shows in a flat bake)
        n[..., :2] *= bump * 1.4
        n /= np.maximum(np.linalg.norm(n, axis=-1, keepdims=True), 1e-4)
        l = np.array(LIGHT, np.float32) / np.linalg.norm(LIGHT)
        h = l + np.array([0, 0, 1], np.float32)
        h /= np.linalg.norm(h)
        ndl = np.clip(n @ l, 0.0, 1.0)
        diffuse = 0.6 + 0.5 * ndl
        # a soft wet highlight (a sharp one, from CS2's roughness, only catches a moving light) and a faint sheen round
        # the rims, where a drop's surface curves away; kept low: baked bright, it read as glossy plastic
        spec = np.clip(n @ h, 0.0, 1.0) ** 40.0 * 0.3 + np.clip(1.0 - n[..., 2], 0.0, 1.0) ** 0.5 * 0.04
        tint = (1.0 - metalness) + metalness * rgb  # metal: the highlight takes the blood's colour
        rgb = np.clip(rgb * diffuse[..., None] + spec[..., None] * tint, 0, 1)
    if ao is not None:
        o = Image.open(ao).convert("RGBA").getchannel("R").resize((c.shape[1], c.shape[0]), Image.LANCZOS)
        rgb = rgb * (0.35 + 0.65 * np.asarray(o).astype(np.float32) / 255.0)[..., None]
    # (float32: Pillow's "F" images are, and the lighting above made it float64)
    pm = np.concatenate([rgb * a[..., None], a[..., None]], -1).astype(np.float32)
    pm = np.stack([np.asarray(Image.fromarray(pm[..., k], "F").resize(size, Image.LANCZOS)) for k in range(4)], -1).clip(0, 1)
    alpha = pm[..., 3:4]
    rgb = np.where(alpha > 1e-4, pm[..., :3] / np.maximum(alpha, 1e-4), 0.0).clip(0, 1)
    return Image.fromarray((np.concatenate([rgb, alpha], -1) * 255).round().astype(np.uint8), "RGBA")


def _floats(d, key):
    return {a.get("m_name"): a.get("m_flValue") for a in d.get(key, []) if isinstance(a, dict)}


def convert(cs2, assets, log):
    groups = _docs(cs2.data_block("scripts/decalgroups.vdata_c", "decalgroups"))
    groups = groups[0] if groups else {}
    mats = {}
    blood_info = {}
    for d in _docs(cs2._run("-b", "DATA", "-e", "vmat_c", "-f", "materials/decals/")):
        if isinstance(d, dict) and "m_materialName" in d:
            tex = {t.get("m_name"): t.get("m_pValue") for t in d.get("m_textureParams", [])}
            mats[d["m_materialName"].lower()] = (d.get("m_shaderName", ""), tex.get("g_tColor"), tex.get("g_tAmbientOcclusion"))
            if "/blood/" in d["m_materialName"]:
                # its normal map, how it's shaded (bump, roughness, metalness) and CS2's world size and fade
                params = _floats(d, "m_floatParams")
                vec = {v.get("m_name"): v.get("m_value") for v in d.get("m_vectorParams", []) if isinstance(v, dict)}
                attrs = _floats(d, "m_floatAttributes")
                blood_info[d["m_materialName"].lower()] = {
                    "normal": tex.get("g_tNormal"), "bump": float(params.get("g_flBumpStrength", 1.0)),
                    "roughness": float((vec.get("TextureRoughness") or [0.3])[0]), "metalness": float(params.get("g_flMetalness", 0.0)),
                    "size": float(attrs.get("DecalWorldWidth", 0.0) or 0.0), "variance": float(attrs.get("DecalSizeVariance", 0.0) or 0.0),
                    "fade": [float(attrs.get("DecalFadeStartTime", 0.0) or 0.0), float(attrs.get("DecalFadeDuration", 0.0) or 0.0)]}
    wanted = {}
    for g in GROUPS + BLOOD:
        for o in groups.get(g if g in BLOOD else "Impact." + g, {}).get("m_vecOptions", []):
            m = mats.get(str(o.get("m_hMaterial", "")).lower())
            if m and m[1]:
                wanted.setdefault(g, []).append((m, float(o.get("m_flProbability", 1.0)), blood_info.get(str(o.get("m_hMaterial", "")).lower())))
    # CS2's projected blood sprays (blood.py: what its blood trails leave on the ground), each under its own name
    sprays = {Path(k).stem: (mats[k], blood_info[k]) for k in blood_info if "/blood_decals_spray_" in k and mats.get(k, (0, None))[1]}
    paths = {p + "_c" for opts in wanted.values() for (m, _, b) in opts for p in (m[1], m[2], b and b["normal"]) if p} \
        | {p + "_c" for (m, b) in sprays.values() for p in (m[1], m[2], b["normal"]) if p} | {k + "_c" for k in KNIFE} | {WISP + "_c"}
    root = _export(cs2, paths, log)
    out_dir = assets / "textures" / "decals"
    out_dir.mkdir(parents=True, exist_ok=True)
    listing = {}
    for g, opts in wanted.items():
        key = g.lower()
        for i, ((shader, color, ao), weight, binfo) in enumerate(opts):
            cp = _png(root, color)
            if cp is None:
                log(f"  ! no decal texture {color}")
                continue
            name = f"{key}_{i}"
            entry = {"texture": f"countercraft:textures/decals/{name}.png", "weight": weight}
            if binfo is not None:
                img = _bake_blood(cp, _png(root, ao) if ao else None, _png(root, binfo["normal"]) if binfo["normal"] else None,
                                  binfo["bump"], binfo["roughness"], binfo["metalness"])
                # smooth (and the mod mipmaps it): it's a splash, not a pixel-art block
                (out_dir / f"{name}.png.mcmeta").write_text(json.dumps({"texture": {"blur": True, "clamp": True}}), encoding="utf-8")
                if binfo["size"] > 0:
                    entry.update(size=binfo["size"], variance=binfo["variance"], fade=binfo["fade"])
            else:
                img = _bake(cp, _png(root, ao) if ao else None, "decalmodulate" in shader)
            img.save(out_dir / f"{name}.png", optimize=True)
            listing.setdefault(key, []).append(entry)
    for name, ((shader, color, ao), binfo) in sorted(sprays.items()):
        cp = _png(root, color)
        if cp is None:
            log(f"  ! no blood spray texture {color}")
            continue
        img = _bake_blood(cp, _png(root, ao) if ao else None, _png(root, binfo["normal"]) if binfo["normal"] else None,
                          binfo["bump"], binfo["roughness"], binfo["metalness"])
        (out_dir / f"{name}.png.mcmeta").write_text(json.dumps({"texture": {"blur": True, "clamp": True}}), encoding="utf-8")
        img.save(out_dir / f"{name}.png", optimize=True)
        listing[name] = [{"texture": f"countercraft:textures/decals/{name}.png", "weight": 1.0}]
    for i, color in enumerate(KNIFE):
        cp = _png(root, color)
        if cp is not None:
            _bake(cp, None, False).save(out_dir / f"knife_{i}.png", optimize=True)
            listing.setdefault("knife", []).append({"texture": f"countercraft:textures/decals/knife_{i}.png", "weight": 1.0})
    wisp = _png(root, WISP)
    if wisp is not None:
        fx = assets / "textures" / "fx"
        fx.mkdir(parents=True, exist_ok=True)
        # alpha only (the particle's colour tints it): white, half size
        a = Image.open(wisp).convert("RGBA").getchannel("A")
        a = a.resize((a.width // 2, a.height // 2), Image.LANCZOS)
        Image.merge("RGBA", (Image.new("L", a.size, 255),) * 3 + (a,)).save(fx / "smoke_wisp.png", optimize=True)
    else:
        log(f"  ! no smoke wisp texture {WISP}")
    (assets / "decals.json").write_text(json.dumps(listing, indent=1), encoding="utf-8")
    log(f"decals: {sum(len(v) for v in listing.values())} bullet holes in {len(listing)} groups")
