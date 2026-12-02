import importlib.util
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

SCRIPT = Path(__file__).with_name("host-transport.py")
spec = importlib.util.spec_from_file_location("host_transport", SCRIPT)
host = importlib.util.module_from_spec(spec)
spec.loader.exec_module(host)


class TransportTest(unittest.TestCase):
    def test_current_boot_ignores_previous_port_and_fails_for_ambiguous_listener(self):
        start = "[HytaleServer] Starting HytaleServer"
        old = "[ServerManager|P] Listening on /0.0.0.0:25501 and took 1ms"
        new = "[ServerManager|P] Listening on /[0:0:0:0:0:0:0:1]:5520 and took 1ms"
        self.assertEqual(host.log_port([start, old, start, new, new]), 5520)
        for lines in ([old, new], [old, start]):
            with self.assertRaises(ValueError):
                host.log_port(lines)

    def test_proc_capture_and_cli_comparison(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            for name, data in {"sys/kernel/random/boot_id":"boot", "sys/net/core/rmem_max":"33554432",
                               "self/ns/net":"fixture", "net/udp":"header\n"}.items():
                dest = root / name
                dest.parent.mkdir(exist_ok=True, parents=True)
                dest.write_text(data)
            table = root / "net/udp6"
            header = "header\n"
            def row(port, inode, drops):
                return f"1: {'0'*32}:{port:04X} {'0'*32}:0000 07 00000000:000000A0 00:00000000 00000000 1000 0 {inode} 2 00000000 {drops}\n"
            table.write_text(header + row(5520,10,3) + row(5520,11,5) + row(25501,12,100))
            before = host.capture(root,5520)
            self.assertEqual(len(before["sockets"]),2)
            self.assertEqual(before["sockets"][0]["rx_queue_bytes"],160)
            table.write_text(header + row(5520,10,9) + row(5520,13,111))
            after = host.capture(root,5520)
            before["time"], after["time"] = "2026-12-01T01:00:00+00:00", "2026-12-01T02:00:00+00:00"
            a,b = root/"old.json",root/"new.json"
            a.write_text(json.dumps(before)); b.write_text(json.dumps(after))
            result = subprocess.run([sys.executable,str(SCRIPT),"--compare",str(a),str(b)],check=True,capture_output=True,text=True)
            self.assertIn("inode=10 additional kernel drops=6", result.stdout)
            self.assertIn("inode=11 socket closed", result.stdout)
            self.assertIn("inode=13 new socket", result.stdout)
            for key,value in (("time",before["time"]),("port",25501),("boot","different"),("namespace",-1)):
                with self.assertRaises(ValueError):
                    host.compare(before,dict(after,**{key:value}))
            after["sockets"][0]["drops"] = 1
            self.assertIn("counter decreased",host.compare(before,after)[0])
            with self.assertRaises(ValueError):
                host.capture(root,1234)


if __name__ == "__main__":
    unittest.main()
