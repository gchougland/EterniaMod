package com.hexvane.eterniamod.perf;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.BlockPosition;
import com.hypixel.hytale.protocol.Packet;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChains;
import com.hypixel.hytale.protocol.packets.world.UpdateBlockDamage;
import com.hypixel.hytale.protocol.packets.world.UpdateBlockDamages;
import com.hypixel.hytale.server.core.io.adapter.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** A short capture on one connection. Network callbacks only add to a bounded in-memory report. */
public final class MiningTrace implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(MiningTrace.class.getName());
    private static final WorkerPools.Key<java.util.concurrent.ScheduledExecutorService> TIMER = WorkerPools.worldTimer("eternia-mining-trace");
    private PacketFilter inbound, outbound;
    private Capture active;
    private String username;
    private boolean closed;

    public synchronized boolean start(PlayerRef player) {
        if (closed || active != null) return false;
        var capture = new Capture();
        active = capture;
        username = player.getUsername();
        try {
            inbound = PacketAdapters.registerInbound((PlayerPacketFilter) (sender, packet) -> {
                if (sender == player && packet instanceof SyncInteractionChains)
                    capture.record(true, sender.getWorldUuid(), packet);
                return false;
            });
            outbound = PacketAdapters.registerOutbound((PlayerPacketFilter) (recipient, packet) -> {
                if (recipient == player && (packet instanceof UpdateBlockDamage || packet instanceof UpdateBlockDamages))
                    capture.record(false, recipient.getWorldUuid(), packet);
                return false;
            });
            TIMER.get().schedule(this::finish, 30, TimeUnit.SECONDS);
            return true;
        } catch (RuntimeException failure) { finish(); throw failure; }
    }

    private synchronized void finish() {
        if (active == null) return;
        if (inbound != null) PacketAdapters.deregisterInbound(inbound);
        if (outbound != null) PacketAdapters.deregisterOutbound(outbound);
        LOG.info("[mining trace] " + username + " " + active.report());
        active = null;
        inbound = outbound = null;
    }

    @Override public synchronized void close() { closed = true; finish(); }

    static final class Capture {
        private final long started = System.nanoTime();
        private final java.time.Instant startTime = java.time.Instant.now();
        private final List<String> samples = new ArrayList<>();
        private static final int LIMIT = 120;

        synchronized void record(boolean incoming, UUID world, Packet packet) {
            if (samples.size() >= LIMIT) return;
            String prefix = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) + "ms world=" + world;
            if (incoming && packet instanceof SyncInteractionChains chains && chains.updates != null) {
                for (var update : chains.updates) {
                    if (samples.size() >= LIMIT) break;
                    if (update == null) continue;
                    var target = update.data == null ? null : update.data.blockPosition;
                    if (update.initial || update.desync || target != null)
                        samples.add(prefix + " input chain=" + update.chainId + " action=" + update.interactionType
                            + " initial=" + update.initial + " desync=" + update.desync + " tool=" + item(update.itemInHandId)
                            + " target=" + position(target));
                    if (update.interactionData == null) continue;
                    for (var op : update.interactionData) {
                        if (samples.size() >= LIMIT) break;
                        if (op != null && op.blockPosition != null)
                            samples.add(prefix + " input chain=" + update.chainId + " state=" + op.state + " target=" + position(op.blockPosition));
                    }
                }
            } else if (!incoming && packet instanceof UpdateBlockDamage hit) {
                samples.add(prefix + " damage target=" + position(hit.blockPosition) + " value=" + hit.damage + " delta=" + hit.delta);
            } else if (!incoming && packet instanceof UpdateBlockDamages batch && batch.cmds != null) {
                for (var hit : batch.cmds) {
                    if (samples.size() >= LIMIT) break;
                    if (hit == null) continue;
                    int index = Short.toUnsignedInt(hit.index);
                    var pos = new BlockPosition(batch.x * ChunkUtil.SIZE + ChunkUtil.xFromIndex(index),
                        batch.y * ChunkUtil.SIZE + ChunkUtil.yFromIndex(index), batch.z * ChunkUtil.SIZE + ChunkUtil.zFromIndex(index));
                    samples.add(prefix + " damage target=" + position(pos) + " value=" + hit.damage + " delta=" + hit.delta);
                }
            }
        }

        private static String item(String id) {
            return id == null ? "unknown" : id.substring(0, Math.min(id.length(), 96)).replace('\n', ' ').replace('\r', ' ');
        }

        private static String position(BlockPosition p) { return p == null ? "unknown" : p.x + "," + p.y + "," + p.z; }

        synchronized String report() {
            return samples.size() + " samples" + (samples.size() == LIMIT ? " (capture limit reached)" : "")
                + " starting " + startTime + System.lineSeparator() + String.join(System.lineSeparator(), samples);
        }
    }
}
