package com.hexvane.eterniamod.portals;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.WaitForDataFrom;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.UUID;
import javax.annotation.Nonnull;

/**
 * The two checks before a Teleporter pad is placed. Teleporter_Place.json asks {@link AdventureOnly} first, then picks
 * the limit from the player's own memories, and Teleporter_Try_Place.json asks {@link Limit}. Vanilla's own count
 * covers every pad in the world, whoever placed it, so on a shared server the first players use up everyone's limit.
 */
public final class PortalPlacement {
    private PortalPlacement() {}

    /** Pads allowed per world at memories level 0 and up, matching Teleporter_Place.json. Levels past the end get the last. */
    private static final int[] LIMITS = {2, 2, 3, 4, 6, 8};

    public static int limit(int level) { return LIMITS[Math.max(0, Math.min(LIMITS.length - 1, level))]; }

    /** Pads belong in adventure worlds only: not the Hub, housing worlds, or copies such as temples and dungeons. */
    static boolean allowedIn(World world) {
        var plugin = PortalBootstrap.plugin();
        var infrastructure = plugin == null ? null : plugin.getInfrastructure();
        return infrastructure != null && infrastructure.world(world.getName()).map(w -> w.role().equals("adventure")).orElse(false);
    }

    /** Whether the player has fewer than {@code limit} pads of their own in this world. Memory only. */
    static boolean underLimit(World world, UUID player, int limit) {
        var index = PortalBootstrap.index();
        return index != null && index.ownersReady() && index.count(player, world.getName()) < limit;
    }

    public static final class AdventureOnly extends SimpleInstantInteraction {
        public static final BuilderCodec<AdventureOnly> CODEC = BuilderCodec.builder(AdventureOnly.class, AdventureOnly::new, SimpleInstantInteraction.CODEC)
            .documentation("Succeeds in an adventure world.").build();

        @Override protected void firstRun(@Nonnull InteractionType type, @Nonnull InteractionContext context, @Nonnull CooldownHandler cooldown) {
            var buffer = context.getCommandBuffer();
            context.getState().state = buffer != null && allowedIn(buffer.getExternalData().getWorld()) ? InteractionState.Finished : InteractionState.Failed;
        }
        @Nonnull @Override public WaitForDataFrom getWaitForDataFrom() { return WaitForDataFrom.Server; }
    }

    public static final class Limit extends SimpleInstantInteraction {
        public static final BuilderCodec<Limit> CODEC = BuilderCodec.builder(Limit.class, Limit::new, SimpleInstantInteraction.CODEC)
            .documentation("Succeeds while the player has placed fewer teleporters in this world than Value.")
            .appendInherited(new KeyedCodec<>("Value", Codec.INTEGER), (o, v) -> o.value = v, o -> Integer.valueOf(o.value), (o, p) -> o.value = p.value).add()
            .build();
        private int value = 2;

        int value() { return value; }

        @Override protected void firstRun(@Nonnull InteractionType type, @Nonnull InteractionContext context, @Nonnull CooldownHandler cooldown) {
            var buffer = context.getCommandBuffer();
            var player = buffer == null ? null : buffer.getComponent(context.getEntity(), PlayerRef.getComponentType());
            context.getState().state = player != null && underLimit(buffer.getExternalData().getWorld(), player.getUuid(), value)
                ? InteractionState.Finished : InteractionState.Failed;
        }
        @Nonnull @Override public WaitForDataFrom getWaitForDataFrom() { return WaitForDataFrom.Server; }
    }
}
