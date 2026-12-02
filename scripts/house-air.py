"""Audit catalog houses, or add the explicit Empty blocks used by Hytale's prefab editor."""
import argparse
import json
import re
from collections import defaultdict
from pathlib import Path


SERVER = Path(__file__).resolve().parents[1] / "src/main/resources/Server"


def missing_air(prefab):
    columns = defaultdict(list)
    occupied = set()
    for block in prefab["blocks"]:
        x, y, z = (block[axis] for axis in "xyz")
        occupied.add((x, y, z))
        # Use the structure itself to bound each column. Furniture, plants and
        # lamps are contents, not evidence of a floor or a ceiling.
        if block["name"].lstrip("*").startswith(("Rock_", "Wood_", "Soil_")):
            columns[x, z].append(y)
    for fluid in prefab.get("fluids", []):
        if fluid["name"] != "Empty":
            occupied.add(tuple(fluid[axis] for axis in "xyz"))
    return [
        dict(x=x, y=y, z=z, name="Empty")
        for (x, z), heights in sorted(columns.items())
        for y in range(min(heights) + 1, max(heights))
        if (x, y, z) not in occupied
    ]


def audit(path, write):
    raw = path.read_bytes().decode("utf-8")
    prefab = json.loads(raw)
    missing = missing_air(prefab)
    if missing and write:
        # Splice only the new records. Preserve numeric precision and the
        # original encoding of entity data, block states, anchors and fluids.
        start = re.search(r'"blocks"\s*:\s*(?=\[)', raw).end()
        _, end = json.JSONDecoder().raw_decode(raw, start)
        insert = len(raw[:end - 1].rstrip())
        newline = "\r\n" if "\r\n" in raw else "\n"
        extra = "".join("," + newline + "    " + json.dumps(block) for block in missing)
        path.write_bytes((raw[:insert] + extra + raw[insert:]).encode("utf-8"))
    print(f"{path.name}: {len(missing)} {'added' if write else 'missing'}")
    return len(missing)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true")
    parser.add_argument("--file", type=Path, help="Check just this finalized house prefab")
    args = parser.parse_args()
    directory = SERVER / "EterniaMod/Buildings"
    paths = [args.file] if args.file else [
        SERVER / "Prefabs" / json.loads((directory / name).read_bytes())["prefabPath"]
        for name in (directory / "catalog.index").read_text().splitlines()
        if name and not name.startswith("#")
    ]
    missing = sum(audit(path, args.write) for path in paths)
    raise SystemExit(1 if missing and not args.write else 0)
