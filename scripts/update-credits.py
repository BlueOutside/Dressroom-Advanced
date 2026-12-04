"""Refresh the offline contributor snapshot from the current Git history."""
import collections
import json
import pathlib
import subprocess
import xml.etree.ElementTree as ET
from urllib.parse import urlparse

ROOT = pathlib.Path(__file__).resolve().parent.parent
metadata = json.loads((ROOT / "app/src/main/res/raw/credits_people.json").read_text(encoding="utf-8"))
people = metadata["people"]
strings = {item.attrib.get("name") for item in ET.parse(
    ROOT / "app/src/main/res/values/strings.xml").getroot()}
names, identities = set(), set()
for person in people:
    name = person["name"]
    if not name.strip() or name in names:
        raise ValueError("Credit names must be nonempty and unique")
    names.add(name)
    if person["body"] not in strings or not person["body"].startswith("credits_"):
        raise ValueError(f"Missing credits description resource for {name}")
    url = urlparse(person["url"])
    if url.scheme != "https" or not url.netloc:
        raise ValueError(f"Credit profile must use an HTTPS URL: {name}")
    if any(not isinstance(number, int) or number <= 0 for number in person.get("prs", [])):
        raise ValueError(f"Invalid PR number for {name}")
    for author in person.get("authors", []):
        if author in identities:
            raise ValueError(f"Git identity belongs to more than one person: {author}")
        identities.add(author)
aliases = {author: person["name"] for person in people for author in person.get("authors", [])}
authors = subprocess.check_output(
    ["git", "log", "HEAD", "--format=%aN"], cwd=ROOT, encoding="utf-8").splitlines()
counts = collections.Counter(aliases.get(name, name) for name in authors
                             if name and not name.endswith("[bot]"))
known = {person["name"]: person for person in people}
contributors = []
for name in sorted(set(counts) | set(known), key=lambda name: (-counts[name], name)):
    person = known.get(name, {})
    contributors.append({"name": name, "commits": counts[name],
                         "initials": person.get("initials", ""),
                         "body": person.get("body", "credits_contributor_body"),
                         "prs": person.get("prs", []),
                         "url": person.get("url", "https://github.com/BlueOutside/Dressroom-Advanced/graphs/contributors")})
snapshot = {
    "revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                         encoding="utf-8").strip(),
    "contributors": contributors
}
target = ROOT / "app/src/main/res/raw/credits_contributors.json"
target.parent.mkdir(parents=True, exist_ok=True)
target.write_text(json.dumps(snapshot, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"Updated credits for {len(contributors)} people.")
