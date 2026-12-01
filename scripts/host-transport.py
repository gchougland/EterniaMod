"""Snapshot Linux UDP listeners from the game server's network namespace.

Run python3 scripts/host-transport.py 25501 before and after a play session.
Compare drops for each matching inode. New sockets start their own counters.
"""

import argparse
import sys
from datetime import datetime, timezone
from pathlib import Path


def matching_sockets(table, port):
    for row in table.splitlines()[1:]:
        fields = row.split()
        if int(fields[1].split(":")[1], 16) != port:
            continue
        rx_queue = int(fields[4].split(":")[1], 16)
        yield fields[9], rx_queue, int(fields[-1])


def snapshot(proc, port):
    print(f"{datetime.now(timezone.utc).isoformat()} UDP port {port}")
    cap = (proc / "sys/net/core/rmem_max").read_text().strip()
    print(f"net.core.rmem_max={cap} bytes")
    found = False
    for family in ("udp", "udp6"):
        table = proc / "net" / family
        if family == "udp6" and not table.exists():
            continue
        for inode, queued, drops in matching_sockets(table.read_text(), port):
            print(f"{family} inode={inode} rx_queue_bytes={queued} drops={drops}")
            found = True
    if not found:
        sys.exit("No matching socket. Check the listening port and network namespace.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int, help="UDP port from the Hytale boot log")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("port must be between 1 and 65535")
    try:
        snapshot(Path("/proc"), args.port)
    except OSError as error:
        sys.exit(f"Cannot read Linux network counters: {error}")
