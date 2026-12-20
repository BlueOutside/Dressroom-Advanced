"""Inventory provider clock declarations and bundled font axes without loading host classes.

Run after a local build. APK hashes and paths come from the existing shim corpus.
Reports stay in the ignored build directory; source review is recorded separately.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[2]


def font_axes(data):
    """Read fvar metadata only; axis presence does not establish module support."""
    if data[:4] == b"ttcf":
        return {"status": "collection-not-inspected", "axes": []}
    if data[:4] not in (b"\x00\x01\x00\x00", b"OTTO", b"true"):
        raise ValueError("unsupported font header")
    count = struct.unpack_from(">H", data, 4)[0]
    for index in range(count):
        tag, _, offset, size = struct.unpack_from(">4sIII", data, 12 + index * 16)
        if offset + size > len(data):
            raise ValueError("font table exceeds file")
        if tag != b"fvar":
            continue
        table = data[offset:offset + size]
        major, minor, start, _, axes, stride, _, _ = struct.unpack_from(">8H", table)
        if major != 1 or stride < 20 or start + axes * stride > size:
            raise ValueError("invalid fvar axis directory")
        result = []
        for axis in range(axes):
            name, low, default, high, flags, name_id = struct.unpack_from(
                ">4siiiHH", table, start + axis * stride)
            result.append({"tag": name.decode("ascii"), "min": low / 65536,
                           "default": default / 65536, "max": high / 65536,
                           "flags": flags, "nameId": name_id})
        return {"status": "variable", "fvarVersion": [major, minor], "axes": result}
    return {"status": "static", "axes": []}


def fonts(apk):
    result = []
    with zipfile.ZipFile(apk) as archive:
        for name in sorted(archive.namelist()):
            if not name.startswith("assets/") or not name.lower().endswith((".ttf", ".otf")):
                continue
            data = archive.read(name)
            item = {"asset": name, "sha256": hashlib.sha256(data).hexdigest()}
            try:
                item.update(font_axes(data))
            except (ValueError, struct.error, UnicodeError) as error:
                item.update(status="inspection-failed", error=str(error))
            result.append(item)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jadx-jar", type=Path, required=True)
    parser.add_argument("--build-dir", type=Path, default=Path(".build/languages-preview"))
    parser.add_argument("--sdk", type=Path, default=Path(os.environ.get(
        "ANDROID_HOME", str(Path.home() / "AppData/Local/Android/Sdk"))))
    parser.add_argument("--extra-apk", type=Path, action="append", default=[])
    args = parser.parse_args()
    build = (ROOT / args.build_dir).resolve()
    output = build / "clock-style-audit"
    output.mkdir(parents=True, exist_ok=True)
    corpus = json.loads((ROOT / "scripts/shims/corpus.json").read_text(encoding="utf-8-sig"))
    if corpus["schema"] != 1:
        raise ValueError("unknown corpus schema")
    extra = {}
    known = {entry["sha256"] for entry in corpus["apks"]}
    for apk in args.extra_apk:
        digest = hashlib.sha256(apk.read_bytes()).hexdigest().upper()
        if digest not in known:
            raise ValueError("unreviewed APK hash: " + str(apk))
        extra[digest] = apk.resolve()
    cp = os.pathsep.join(map(str, (args.jadx_jar.resolve(), build / "module.jar",
                                  build / "test-libs/org.json-20240303.jar",
                                  args.sdk / "platforms/android-36/android.jar")))
    classes = output / "classes"
    classes.mkdir(exist_ok=True)
    subprocess.run(["javac", "-J-Xmx512m", "--release", "17", "-encoding", "UTF-8",
                    "-cp", cp, "-d", str(classes),
                    str(ROOT / "scripts/clock-audit/Inventory.java"),
                    str(ROOT / "scripts/apk-audit/Scan.java")], check=True)
    review = json.loads((ROOT / "docs/compatibility/clock-style-families.json").read_text())
    reviewed = {name for family in review["families"] for name in family["classes"]}
    results = []
    for entry in corpus["apks"]:
        if entry["role"] != "provider":
            continue
        apk = extra.get(entry["sha256"])
        if apk is None and entry.get("path"):
            apk = ROOT / entry["path"]
        item = {"id": entry["id"], "sha256": entry["sha256"]}
        if apk is None or not apk.is_file():
            item["status"] = "missing-required" if entry["required"] else "not-supplied"
        elif hashlib.sha256(apk.read_bytes()).hexdigest().upper() != entry["sha256"]:
            item["status"] = "hash-mismatch"
        else:
            report_path = output / (entry["sha256"][:12].lower() + ".json")
            subprocess.run(["java", "-Xms32m", "-Xmx512m", "-XX:+UseSerialGC", "-cp",
                            str(classes) + os.pathsep + cp,
                            "dev.denver.dressroomadvanced.Inventory", str(apk), str(report_path)],
                           check=True, stdout=subprocess.DEVNULL)
            report = json.loads(report_path.read_text())
            concrete = {clock["class"] for clock in report["clocks"] if not clock["abstract"]}
            types = {name: value for name, value in report["typeConstants"].items()
                     if name.startswith("TYPE_")}
            report["bundledFonts"] = fonts(apk)
            report["id"] = entry["id"]
            report["sha256"] = entry["sha256"]
            report["unreviewedConcreteClasses"] = sorted(concrete - reviewed)
            report["referenceClassesAbsent"] = sorted(reviewed - concrete)
            report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
            item.update(status="inventoried", concreteClasses=len(concrete),
                        namedTypes=len(types), distinctTypeValues=len(set(types.values())),
                        fonts=len(report["bundledFonts"]),
                        variableFonts=sum(font["status"] == "variable" for font in report["bundledFonts"]),
                        unreviewedConcreteClasses=sorted(concrete - reviewed),
                        report=report_path.name)
        results.append(item)
        print(item["id"] + ": " + item["status"] +
              (f", {item['concreteClasses']} concrete classes, {item['namedTypes']} named types, "
               f"{item['variableFonts']}/{item['fonts']} variable font assets"
               if item["status"] == "inventoried" else ""), flush=True)
    (output / "summary.json").write_text(json.dumps({
        "scope": "Declaration and font metadata inventory; selectable styles and rendered output require separate checks",
        "sourceReview": "docs/compatibility/clock-style-families.json", "providers": results}, indent=2) + "\n",
        encoding="utf-8")
    if any(item["status"] in ("missing-required", "hash-mismatch") for item in results):
        raise SystemExit("required clock corpus input unavailable or changed")


if __name__ == "__main__":
    main()
