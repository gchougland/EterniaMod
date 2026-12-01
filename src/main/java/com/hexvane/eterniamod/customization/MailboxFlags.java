package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.MailService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Raises the flag on a placed mailbox, with a letter in its slot, while its plot's owner has unread mail, and lowers it
 * when they have read everything. The mailbox block has a "Mail" state whose model shows the flag up and the letter.
 * Who has unread mail comes from memory ({@link UnreadMailTracker}): letters sent and read update it as they commit, and
 * a slow reload on this class's own worker thread is the backstop. The repeating pass never waits on the database.
 * Only loaded mailboxes are touched, on their own world's thread.
 */
public final class MailboxFlags implements AutoCloseable {
    public static final String PROP_ID = "qa_mailbox";
    public static final String BLOCK_ID = "Eternia_QA_Mailbox";
    public static final String MAIL_STATE = "Mail";
    private static final long PERIOD_SECONDS = 5;

    private final EterniaModPlugin plugin;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-mailbox-flags").factory());
    private final UnreadMailTracker tracker;
    private volatile ScheduledFuture<?> task;

    public MailboxFlags(EterniaModPlugin plugin) {
        this.plugin = plugin;
        this.tracker = new UnreadMailTracker(() -> plugin.getServices().mail().unreadLetters(), worker, () -> System.nanoTime() / 1_000_000,
            new UnreadMailTracker.Health() {
                @Override public void failing(Throwable cause) {
                    plugin.getLogger().atWarning().log("Mailbox flags could not read the mail (%s); keeping the last known flags and retrying", cause.toString());
                }
                @Override public void recovered(int failedAttempts) {
                    plugin.getLogger().atInfo().log("Mailbox flags read the mail again after %d failed attempts", failedAttempts);
                }
            });
    }

    public void start() {
        plugin.getServices().mail().onUnreadChanged(new MailService.UnreadListener() {
            @Override public void unread(UUID recipient, String letter) { tracker.unread(recipient, letter); }
            @Override public void read(UUID recipient, String letter) { tracker.read(recipient, letter); }
        });
        task = HytaleServer.SCHEDULED_EXECUTOR.scheduleAtFixedRate(this::pass, PERIOD_SECONDS, PERIOD_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        ScheduledFuture<?> running = task;
        if (running != null) running.cancel(false);
        try { plugin.getServices().mail().onUnreadChanged(null); } catch (RuntimeException alreadyClosed) { /* services are gone */ }
        tracker.close();
        worker.shutdown();
    }

    private void pass() {
        try {
            tracker.tick();
            UnreadMailTracker.View unread = tracker.view();
            for (World world : Universe.get().getWorlds().values()) {
                if (!world.isAlive()) continue;
                HubPlotManager plots = EterniaWorldRegistries.existing(world);
                if (plots == null) continue;
                List<Mailbox> boxes = new ArrayList<>();
                for (HubPlotRecord plot : plots.listPlots()) {
                    Owner owner = HousingAccess.owner(plot);
                    if (owner == null || owner.kind() != Owner.Kind.PLAYER) continue;
                    for (HubPlotProp prop : plot.getProps())
                        if (PROP_ID.equals(prop.getPropId())) boxes.add(new Mailbox(owner.id(), prop.getAnchorX(), prop.getAnchorY(), prop.getAnchorZ()));
                }
                boxes.removeIf(box -> unread.hasUnread(box.owner()) == null);
                if (boxes.isEmpty()) continue;
                world.execute(() -> { for (Mailbox box : boxes) show(world, box, unread.hasUnread(box.owner())); });
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Mailbox flags could not be updated");
        }
    }

    private record Mailbox(UUID owner, int x, int y, int z) {}

    private static void show(World world, Mailbox box, boolean mail) {
        var chunkStore = world.getChunkStore();
        var sectionRef = chunkStore.getChunkSectionReferenceAtBlock(box.x(), box.y(), box.z());
        if (sectionRef == null || !sectionRef.isValid()) return;
        var section = chunkStore.getStore().getComponent(sectionRef, BlockSection.getComponentType());
        if (section == null) return;
        BlockType current = BlockType.getAssetMap().getAsset(section.get(box.x(), box.y(), box.z()));
        if (current == null) return;
        String base = Objects.requireNonNullElse(current.getDefaultStateKey(), current.getId());
        if (!BLOCK_ID.equals(base)) return;
        boolean showing = MAIL_STATE.equals(current.getStateForBlock(current));
        if (showing == mail) return;
        BlockOperations.setBlockInteractionState(chunkStore, sectionRef, box.x(), box.y(), box.z(), current, mail ? MAIL_STATE : "default", false);
    }
}
