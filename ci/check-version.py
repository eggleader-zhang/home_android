"""Version names are immutable. The release job also locks its own copy of this ledger."""
import json
import os
import re
import subprocess
from pathlib import Path

ledger = json.loads(Path("ci/versions.json").read_text())
previous = (0, 0, 0)
for code, row in enumerate(ledger, 1):
    name = row["version"]
    if not re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", name):
        raise ValueError("Invalid release name")
    current = tuple(map(int, name.split(".")))
    if row["code"] != code or current <= previous:
        raise ValueError("Use the next version code and a newer version")
    previous = current
tag = os.environ.get("GITHUB_REF", "").removeprefix("refs/tags/")
if tag.startswith("v") and tag != "v" + ledger[-1]["version"]:
    raise ValueError("Tag does not match release ledger")
if subprocess.run(["git", "rev-parse", "-q", "--verify", "HEAD^"], stdout=subprocess.DEVNULL).returncode == 0:
    old = subprocess.run(["git","show","HEAD^:ci/versions.json"], capture_output=True)
    if old.returncode == 0:
        prev = json.loads(old.stdout)
        if ledger[:len(prev)] != prev:
            raise ValueError("Existing version entries must not change")
print("Building", ledger[-1]["version"], "code", len(ledger))
