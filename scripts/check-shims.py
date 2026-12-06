"""Keep compatibility infrastructure independent of individual Samsung releases."""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/dev/denver/dressroomadvanced"
errors = []
for name in ("NativeContract", "Reflect", "DexSignatures", "HookTransaction",
             "ContractChecks", "NativeDependency", "ObservableRepository", "EditorAbi", "ClockAbi"):
    paths = list(SOURCE.rglob(name + ".java"))
    if paths != [SOURCE / "compat/core" / (name + ".java")]:
        errors.append(f"{name} must have one implementation under compat/core")
for path in SOURCE.rglob("*.java"):
    text = path.read_text(encoding="utf-8")
    if re.search(r"OneUi95Editor\.(unique|call|openBody)\s*\(", text):
        errors.append(f"{path.relative_to(ROOT)}: shared helper belongs in compat/core or compat/shared")
    if re.search(r"RuntimeWidgetHooks\.(widgetMember|resolveControllerMember|resolveControllerProvider)\s*\(", text):
        errors.append(f"{path.relative_to(ROOT)}: dependency access belongs in NativeDependency")
    if "compat" in path.relative_to(SOURCE).parts and re.search(r"PlatformGate\.oneUiVersion\s*\(", text):
        errors.append(f"{path.relative_to(ROOT)}: select the loaded APK ABI rather than the host OS")
corpus = json.loads((ROOT / "scripts/shims/corpus.json").read_text(encoding="utf-8"))
if corpus["schema"] != 1:
    errors.append("Unknown shim corpus schema")
ids = set()
seen = set()
families = {"editor": {"EARLY", "LEGACY", "MODERN", "REVISED"},
            "provider": {"NATIVE_HEIGHTS", "LIST_HEIGHTS", "FONT_HEIGHTS"}}
for entry in corpus["apks"]:
    if entry["id"] in ids:
        errors.append(f"Duplicate corpus ID: {entry['id']}")
    ids.add(entry["id"])
    if entry["role"] not in families or entry["abi"] not in families[entry["role"]]:
        errors.append(f"Invalid corpus ABI: {entry['id']}")
    if not re.fullmatch(r"[0-9A-F]{64}", entry["sha256"]):
        errors.append(f"Missing reviewed APK fingerprint: {entry['id']}")
    seen.add((entry["role"], entry["abi"]))
for role, abis in families.items():
    for abi in abis:
        if (role, abi) not in seen:
            errors.append(f"No declared corpus fixture for {role}/{abi}")
if errors:
    raise SystemExit("\n".join(errors))
print(f"Shim layout, shared dependencies and {len(ids)} corpus expectations pass.")
