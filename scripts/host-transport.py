"""Read-only Linux UDP diagnostics. Run --help for the capture and comparison options."""
import argparse
import json
import re
import sys
from datetime import datetime, timezone
from pathlib import Path


def log_port(lines):
    ports = set()
    for line in lines:
        if "[HytaleServer] Starting HytaleServer" in line:
            ports.clear()
        match = re.search(r"\[ServerManager\|P\]\s+Listening on /\S+:(\d+) and took", line)
        if match:
            ports.add(int(match[1]))
    if len(ports) != 1:
        raise ValueError("Cannot determine one listening port from the latest boot. Specify the port explicitly.")
    return ports.pop()


def matching_sockets(table, port):
    for row in table.splitlines()[1:]:
        fields = row.split()
        if not fields:
            continue
        if len(fields) < 13:
            raise ValueError("UDP table is missing the drop counter.")
        if int(fields[1].split(":")[1], 16) == port:
            yield {"address": fields[1], "inode": int(fields[9]), "rx_queue_bytes": int(fields[4].split(":")[1], 16),
                   "drops": int(fields[-1])}


def capture(proc, port):
    sockets = []
    for family in ("udp", "udp6"):
        table = proc / "net" / family
        if family == "udp6" and not table.exists():
            continue
        sockets.extend(dict(row, family=family) for row in matching_sockets(table.read_text(), port))
    if not sockets:
        raise ValueError("No matching socket. Check the port and network namespace.")
    return {"time": datetime.now(timezone.utc).isoformat(), "port": port,
            "boot": (proc / "sys/kernel/random/boot_id").read_text().strip(),
            "namespace": (proc / "self/ns/net").stat().st_ino,
            "rmem_max": int((proc / "sys/net/core/rmem_max").read_text()), "sockets": sockets}


def compare(before, after):
    if any(before[k] != after[k] for k in ("boot", "namespace", "port")):
        raise ValueError("Different boot, network namespace, or port. Capture a new baseline.")
    if datetime.fromisoformat(after["time"]) <= datetime.fromisoformat(before["time"]):
        raise ValueError("The second capture must be later than the first.")
    def indexed(sample):
        return {(s["family"], s["address"], s["inode"]): s["drops"] for s in sample["sockets"]}
    old, new = indexed(before), indexed(after)
    lines = []
    for key in sorted(old.keys() | new.keys()):
        if key not in old:
            result = "new socket, no baseline"
        elif key not in new:
            result = "socket closed, no ending counter"
        elif new[key] < old[key]:
            result = "counter decreased, no comparable delta"
        else:
            result = f"additional kernel drops={new[key] - old[key]}"
        lines.append(f"{key[0]} inode={key[2]} {result}")
    return lines


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("port", nargs="?", type=int, help="UDP port from the current Hytale boot")
    source.add_argument("--log", type=Path, help="detect the port from the latest boot in this server log")
    source.add_argument("--compare", nargs=2, type=Path, metavar=("BEFORE", "AFTER"), help="compare two JSON captures offline")
    parser.add_argument("--json", action="store_true", help="print a machine-readable capture for later comparison")
    args = parser.parse_args()
    if args.compare:
        if args.json:
            parser.error("--json applies to captures only")
        for line in compare(*(json.loads(p.read_text(encoding="utf-8-sig")) for p in args.compare)):
            print(line)
        return
    port = args.port
    if args.log:
        with args.log.open(encoding="utf-8-sig", errors="replace") as lines:
            port = log_port(lines)
    if not 1 <= port <= 65535:
        parser.error("port must be between 1 and 65535")
    result = capture(Path("/proc"), port)
    if args.json:
        print(json.dumps(result))
    else:
        print(f"{result['time']} UDP port {port}\nnet.core.rmem_max={result['rmem_max']} bytes")
        for s in result["sockets"]:
            print(f"{s['family']} inode={s['inode']} rx_queue_bytes={s['rx_queue_bytes']} drops={s['drops']}")


if __name__ == "__main__":
    try:
        main()
    except (KeyError, TypeError, ValueError, OSError) as error:
        sys.exit(f"Cannot inspect transport: {error}")
