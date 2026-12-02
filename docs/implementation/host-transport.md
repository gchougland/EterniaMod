# Check the game server's UDP receive capacity

Run these read-only commands in the game server's Linux network namespace. If the hosting panel only accepts game commands, send the procedure to the provider. No restart or settings change is required for these measurements.

1. Use the log for the running process. The December 1 logs contain boots with different UDP ports. Record the current player count and time. Capture the baseline before normal peak play.

   ```sh
   python3 scripts/host-transport.py --log /path/to/current_server.log --json > before.json
   ```

2. During the same boot have one player stay connected while another reconnects. Confirm they can hear each other in both directions. Record player counts, the test times and any symptoms. Then capture again and compare.

   ```sh
   python3 scripts/host-transport.py --log /path/to/current_server.log --json > after.json
   python3 scripts/host-transport.py --compare before.json after.json
   ```

3. A positive delta means the kernel reported new drops on that socket during the interval. A zero delta applies only to that socket and interval. A replacement socket or reset counter has no comparable delta. Neither these counters nor a QUIC retransmission identifies the cause of a world freeze. Authentication rejections should be investigated separately.

If the log is unavailable, supply the confirmed listening port in place of `--log /path/to/current_server.log`. Consult the provider if the boot log warns about a small effective receive buffer. After any provider change, check the next planned boot and start a fresh before/after pair. A boot without a warning does not report the exact buffer size.
