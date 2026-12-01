"""Inspect Samsung graphical content ZIPs without installing or extracting them.

Usage: python scripts/inspect-graphical-wallpaper.py pack.zip [other.zip ...]
The output describes asset contracts and foreground candidates, not a runtime mask.
"""

import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import struct
import xml.etree.ElementTree as ET
import zipfile


def load_model(data):
    # libGDX accepts trailing commas. Remove them outside JSON strings only.
    text = data.decode("utf-8-sig")
    output, quoted, escaped = [], False, False
    for index, character in enumerate(text):
        if not quoted and character == ",":
            following = index + 1
            while following < len(text) and text[following].isspace():
                following += 1
            if following < len(text) and text[following] in "}]":
                continue
        output.append(character)
        if escaped:
            escaped = False
        elif quoted and character == "\\":
            escaped = True
        elif character == '"':
            quoted = not quoted
    return json.loads("".join(output))


def walk_nodes(nodes):
    for node in nodes:
        yield node
        yield from walk_nodes(node.get("children", []))


def form_contract(form):
    effects = []
    for scene in form.findall(".//scene"):
        for effect in scene.findall("effect"):
            effects.append({
                "scene": scene.get("id"), **effect.attrib,
                "targets": [{**target.attrib,
                             "properties": [{"property": prop.tag, **prop.attrib,
                                             "states": [state.attrib for state in prop.findall("state")]}
                                            for prop in target]}
                            for target in effect.findall("target")],
            })
    return {
        "type": form.get("type"),
        "cameras": [c.attrib for c in form.findall(".//camera")],
        "model_settings": [m.attrib for m in form.findall(".//model")],
        "nodes": [{**n.attrib, "rigid_body": body.attrib if body is not None else None}
                  for n in form.findall(".//node") for body in [n.find("rigidBody")]],
        "effects": effects,
        "shaders": [{**shader.attrib,
                     "uniform_bindings": [{"phase": phase.tag, **accessor.attrib}
                                          for phase in shader for accessor in phase.findall("accessor")]}
                    for shader in form.findall(".//shader")],
    }


def node_role(node, form, model_file):
    settings = [m for m in form["model_settings"]
                if PurePosixPath(m.get("file", "")).name == PurePosixPath(model_file).name]
    backgrounds = {m["backgroundNode"] for m in settings if m.get("backgroundNode")}
    nodes = form["nodes"]
    config = next((n for n in nodes if n.get("id") == node["id"]), {})
    body = config.get("rigid_body")
    if node["id"] in backgrounds:
        return "background-excluded"
    if any(n.get("shadowId") == node["id"] for n in nodes):
        return "shadow-excluded"
    if body and body.get("shape") == "ground":
        return "ground-excluded"
    if body and float(body.get("mass", "0")) > 0:
        return "physics-foreground-candidate"
    if config.get("oscillatory") == "true":
        return "animated-foreground-candidate"
    if any(t.get("type") == "node" and t.get("id") == node["id"]
           for e in form["effects"] if e.get("trigger") == "tilt" for t in e["targets"]):
        return "tilt-driven-foreground-candidate"
    if body and (body.get("bodyType") == "STATIC" or float(body.get("mass", "0")) == 0):
        return "static-collider-unclassified"
    shader_materials = {shader.get("materialId") for shader in form["shaders"]}
    if any(part.get("materialid") in shader_materials for part in node.get("parts", [])):
        return "shader-surface-unclassified"
    if backgrounds and node.get("parts"):
        return "scene-foreground-candidate"
    return "unclassified"


def inspect(path):
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        if any(entry.file_size > 64 * 1024 * 1024 for entry in entries):
            raise ValueError("Oversized graphical asset")
        if sum(entry.file_size for entry in entries) > 256 * 1024 * 1024:
            raise ValueError("Oversized graphical content pack")
        root = ET.fromstring(archive.read("wallpaper.xml"))
        content = root.find("content")
        if content is None or content.get("type") != "graphical":
            raise ValueError("Not a graphical wallpaper content pack")
        forms = [form_contract(form) for form in root.findall(".//formfactor")]
        models = []
        for entry in entries:
            if not entry.filename.endswith(".g3dj"):
                continue
            data = load_model(archive.read(entry))
            meshes = {}
            for mesh in data.get("meshes", []):
                for part in mesh.get("parts", []):
                    meshes[part["id"]] = {
                        "primitive": part["type"],
                        "triangles": len(part["indices"]) // 3 if part["type"] == "TRIANGLES" else None,
                        "skinned": any(a.startswith("BLENDWEIGHT") for a in mesh["attributes"]),
                    }
            materials = {material["id"]: material for material in data.get("materials", [])}
            nodes = []
            for node in walk_nodes(data.get("nodes", [])):
                roles = {form["type"]: node_role(node, form, entry.filename) for form in forms}
                distinct_roles = set(roles.values())
                role = next(iter(distinct_roles)) if len(distinct_roles) == 1 else "form-factor-dependent"
                parts = []
                for part in node.get("parts", []):
                    material = materials.get(part["materialid"], {})
                    textures = []
                    for texture in material.get("textures", []):
                        name = str(PurePosixPath(entry.filename).parent / texture["filename"])
                        info = {"name": name, "usage": texture.get("type")}
                        if name.endswith(".png") and name in archive.namelist():
                            with archive.open(name) as stream:
                                header = stream.read(33)
                            if header.startswith(b"\x89PNG\r\n\x1a\n") and len(header) >= 26:
                                info["size"] = list(struct.unpack(">II", header[16:24]))
                                info["alpha_channel"] = header[25] in (4, 6)
                        textures.append(info)
                    parts.append({
                        "id": part["meshpartid"], **meshes[part["meshpartid"]],
                        "material": part["materialid"], "opacity": material.get("opacity", 1),
                        "textures": textures,
                    })
                nodes.append({"id": node["id"], "role": role,
                              "roles_by_form_factor": roles, "parts": parts,
                              "child_nodes": [child["id"] for child in node.get("children", [])]})
            models.append({"file": entry.filename, "nodes": nodes,
                           "animations": [a.get("id") for a in data.get("animations", [])]})
        return {
            "pack": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
            "content": content.attrib,
            "form_factors": forms,
            "rendering_features": {
                "tilt_camera": any(t.get("type") == "camera" for f in forms
                                   for e in f["effects"] if e.get("trigger") == "tilt" for t in e["targets"]),
                "tilt_nodes": any(t.get("type") == "node" for f in forms
                                  for e in f["effects"] if e.get("trigger") == "tilt" for t in e["targets"]),
                "physics": any(n["rigid_body"] is not None for f in forms for n in f["nodes"]),
                "buoyancy": root.find(".//buoyancy") is not None,
                "oscillation": root.find(".//oscillation") is not None,
                "custom_shaders": any(f["shaders"] for f in forms),
                "skinning": any(p["skinned"] for m in models for n in m["nodes"] for p in n["parts"]),
            },
            "scene_opacity_effects": [{"node": target.get("id"),
                                       "states": [state.attrib for state in target.findall("alpha/state")]}
                                      for target in root.findall(".//target") if target.find("alpha") is not None],
            "custom_shader_files": [e.filename for e in entries if e.filename.endswith((".vert", ".frag", ".glsl"))],
            "models": models,
            "runtime_requirements": ["active engine/source and form factor", "actual camera and viewport",
                                     "current model, parent and node transforms", "material/scene opacity",
                                     "native depth/cull state and occluding surfaces",
                                     "custom shader and skinning checks"],
        }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packs", nargs="+", type=Path)
    args = parser.parse_args()
    print(json.dumps([inspect(path) for path in args.packs], ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
