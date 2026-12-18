package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import java.util.UUID;

public final class HousingAccess {
    private HousingAccess() {}
    public static Owner owner(HubPlotRecord plot){return plot.getGuildOwnerUuid()!=null?Owner.guild(plot.getGuildOwnerUuid()):plot.getOwnerUuid()==null?null:Owner.player(plot.getOwnerUuid());}
    public static boolean locked(EterniaModPlugin plugin,HubPlotRecord plot) {
        Owner owner=owner(plot);var property=plot.getPlotId();
        return plugin.getServices().batch(()->locked(plugin.getServices(),owner,property));
    }
    /** Read the slot and journal inside the caller's storage batch. */
    public static boolean locked(EterniaServices services,Owner owner,UUID property){
        if(owner==null)return true;
        // A plot with no record (local test fixtures, plots older than records) is not locked by it; one with a record is
        // locked while it is not active.
        var slot=services.housing().slot(property).orElse(null);
        if(slot!=null&&(slot.state()!=HousingService.State.ACTIVE||!slot.owner().equals(owner)))return true;
        return services.journal().unfinished().stream().anyMatch(op->op.owner().equals(owner)&&op.blocksHousing());
    }
    private static final java.util.Set<String> USE_DURING_LOCK=java.util.Set.of("housing.door.use","housing.bed.use","housing.bench.use");
    public static boolean can(EterniaModPlugin plugin,HubPlotRecord plot,UUID player,String capability){
        Owner owner=owner(plot);var property=plot.getPlotId();
        boolean guest=capability.equals("housing.door.use")&&com.hexvane.eterniamod.inventory.ui.NativeShopTravel.isGuest(player,plot);
        // Doors, beds and benches change nothing a recovery depends on, so an unfinished operation never shuts you out.
        boolean use=USE_DURING_LOCK.contains(capability);
        var services=plugin.getServices();
        return services.batch(()->allowed(services,owner,property,player,capability,use,guest));
    }

    /**
     * {@link #can} answered from committed records kept in memory: plots, unfinished operations, guild roles and
     * friend shares. No storage, so it is safe in the block protection systems, which must decide during the engine's
     * event on the world thread. The copies are updated as each change commits and this server is their only writer,
     * so the answer is the current committed one.
     */
    public static boolean canNow(EterniaModPlugin plugin,HubPlotRecord plot,UUID player,String capability){
        Owner owner=owner(plot);var property=plot.getPlotId();
        if(owner==null)return false;
        boolean guest=capability.equals("housing.door.use")&&com.hexvane.eterniamod.inventory.ui.NativeShopTravel.isGuest(player,plot);
        boolean use=USE_DURING_LOCK.contains(capability);
        var services=plugin.getServices();
        if(!use&&lockedNow(services,owner,property))return false;
        return guest || permittedNow(services,owner,player,capability);
    }

    private static boolean permittedNow(EterniaServices services,Owner owner,UUID player,String capability) {
        return owner.equals(Owner.player(player))
            ||owner.kind()==Owner.Kind.GUILD&&services.guilds().canNow(player,owner.id(),capability)
            ||owner.kind()==Owner.Kind.PLAYER&&services.friends().allowsNow(owner.id(),player,capability);
    }
    /** True while an unfinished pack, move or other housing operation holds this plot. From memory, like {@link #canNow}. */
    public static boolean lockedNow(EterniaModPlugin plugin,HubPlotRecord plot){
        Owner owner=owner(plot);
        return owner==null||lockedNow(plugin.getServices(),owner,plot.getPlotId());
    }
    private static boolean lockedNow(EterniaServices services,Owner owner,UUID property){
        var slot=services.housing().slotNow(property).orElse(null);
        if(slot!=null&&(slot.state()!=HousingService.State.ACTIVE||!slot.owner().equals(owner)))return true;
        return services.journal().hasHousingLockNow(owner);
    }

    /** For station access reads using immutable identities captured on the world thread. */
    public static boolean needsStationAccessCheck(Owner owner, UUID player) {
        return owner != null && (owner.kind() == Owner.Kind.GUILD || owner.equals(Owner.player(player))
            || owner.kind() == Owner.Kind.PLAYER && FriendService.needed("housing.prop.place") != null);
    }

    public static boolean canManageStations(EterniaServices services, Owner owner, UUID property, UUID player) {
        return canUseStation(services, owner, property, player, "housing.prop.place");
    }

    /** Display-only check for the tracker, using the latest committed roles and housing locks. */
    public static boolean canTrackStationsNow(EterniaServices services, Owner owner, UUID property, UUID player) {
        if (!needsStationAccessCheck(owner, player) || lockedNow(services, owner, property)) return false;
        return permittedNow(services, owner, player, "housing.prop.place")
            || owner.kind() == Owner.Kind.GUILD && (permittedNow(services, owner, player, GuildService.BOOST_STATIONS)
                || permittedNow(services, owner, player, GuildService.COLLECT_STATIONS));
    }

    public static boolean canUseStation(EterniaServices services, Owner owner, UUID property, UUID player, String guildCapability) {
        String capability = owner != null && owner.kind() == Owner.Kind.GUILD ? guildCapability : "housing.prop.place";
        return allowed(services, owner, property, player, capability, false, false);
    }

    public static boolean canUseStationNow(EterniaServices services, Owner owner, UUID property, UUID player, String guildCapability) {
        if (!needsStationAccessCheck(owner, player) || lockedNow(services, owner, property)) return false;
        return permittedNow(services, owner, player, owner.kind() == Owner.Kind.GUILD ? guildCapability : "housing.prop.place");
    }

    public static boolean canPreviewPacking(EterniaServices services, Owner owner, UUID property, UUID player) {
        return owner != null && !lockedNow(services, owner, property) && permittedNow(services,owner,player,HousingCustody.PACK);
    }

    private static boolean allowed(EterniaServices services, Owner owner, UUID property, UUID player,
                                   String capability, boolean use, boolean guest) {
        return owner != null && (use || !locked(services, owner, property))
            && (owner.equals(Owner.player(player)) || guest
                || owner.kind() == Owner.Kind.GUILD && services.guilds().can(player, owner.id(), capability)
                || owner.kind() == Owner.Kind.PLAYER && services.friends().allows(owner.id(), player, capability));
    }
}
