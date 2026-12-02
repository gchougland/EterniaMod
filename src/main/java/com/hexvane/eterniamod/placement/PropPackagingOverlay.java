package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.prop.PropBoundsUtil;
import com.hexvane.eterniamod.prop.PropLookupUtil;
import com.hypixel.hytale.protocol.packets.player.ClearDebugShapes;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.UUID;
import java.util.Set;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.housing.HousingCustody;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

public final class PropPackagingOverlay {
    private record OverlayKey(UUID property,UUID actor,Owner owner,UUID attached) {}
    private record Snapshot(Set<UUID> allowed, long expires) {}
    private record Access(OverlayKey key, CompletableFuture<Snapshot> result) {}
    private static final Map<PlayerRef, Access> access = new WeakHashMap<>();
    private PropPackagingOverlay() {}

    /** A slow lookup never queues another request for this player or stalls their world. */
    private static synchronized boolean visible(PlayerRef viewer, OverlayKey key, UUID instance,
            HubPlotRecord plot, EterniaServices services) {
        var current = access.get(viewer);
        if (current != null && !current.result().isDone()) return false;
        if (current != null && current.key().equals(key)) {
            var snapshot = current.result().getNow(null);
            if (snapshot != null && System.nanoTime() < snapshot.expires()) return snapshot.allowed().contains(instance);
        }
        var candidates = plot.getProps().stream().map(HubPlotProp::getInstanceId)
            .filter(java.util.Objects::nonNull).collect(Collectors.toUnmodifiableSet());
        var result = SocialUiBootstrap.supply(services, () -> {
            if (!HousingAccess.canPreviewPacking(services, key.owner(), key.property(), key.actor()))
                return Set.<UUID>of();
            var guild = services.guilds().membershipNow(key.actor()).map(m -> m.guildId()).orElse(null);
            boolean reserve = guild != null && services.guilds().canNow(key.actor(), guild, HousingCustody.RESERVE);
            return services.provenance().findAll(candidates).stream()
                .filter(item -> key.property().equals(item.propertyId()))
                .filter(item -> HousingCustody.allows(key.owner(), key.attached(), item.owner(), true, guild, reserve))
                .map(item -> item.id()).collect(Collectors.toUnmodifiableSet());
        }).handle((allowed, failure) -> new Snapshot(failure == null ? allowed : Set.of(),
            System.nanoTime() + TimeUnit.SECONDS.toNanos(5)));
        access.put(viewer, new Access(key, result));
        return false;
    }

    public static void clearFor(@Nullable PlayerRef player) {
        if (player == null) {
            return;
        }
        player.getPacketHandler().write(new ClearDebugShapes());
    }

    public static void sendForOwnedPlot(
        @Nonnull PlayerRef playerRef,
        @Nonnull Ref<EntityStore> ref,
        @Nonnull Store<EntityStore> store,
        @Nonnull EterniaModPlugin plugin
    ) {
        UUIDComponent uc = store.getComponent(ref, UUIDComponent.getComponentType());
        if (uc == null) {
            clearFor(playerRef);
            return;
        }
        World world = store.getExternalData().getWorld();
        HubPlotManager plotManager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        HubPlotRecord plot = PropBoundsUtil.findAimedPlot(plotManager.listPlots(), ref, store, plugin, 64.0);
        if (plot == null) plot = plotManager.findPlotAtPlayerOrTarget(ref, store);
        if (plot == null) {
            var viewer = uc.getUuid();
            world.execute(() -> PropPackHighlight.clear(world, viewer));
            return;
        }
        PropLookupUtil.PropMatch highlightMatch = PropBoundsUtil.findPropAlongLookRay(plot, ref, store, plugin, 64.0);
        HubPlotProp highlighted = highlightMatch != null ? highlightMatch.prop() : null;
        var property=plot.getPlotId();var actor=uc.getUuid();var owner=HousingAccess.owner(plot);var attached=plot.getAttachedGuildUuid();
        HubPlotProp target = highlighted != null && visible(playerRef, new OverlayKey(property,actor,owner,attached),
            highlighted.getInstanceId(), plot, plugin.getServices()) ? highlighted : null;
        world.execute(() -> PropPackHighlight.show(world, actor, target, plugin));
    }

}
