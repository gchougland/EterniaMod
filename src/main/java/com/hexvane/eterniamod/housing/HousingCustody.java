package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import java.util.UUID;

/** Plot edit authority and inventory custody are separate; neither implies the other. */
public final class HousingCustody {
    private HousingCustody() {}
    public static final String PLACE="housing.prop.place",PACK="housing.prop.pack",RESERVE="inventory.reserve_for_build";
    public static String placementCapability(com.hexvane.eterniamod.prop.PropDefinition definition) {
        return com.hexvane.eterniamod.placement.HexPlacement.isGenerator(definition)
            ? com.hexvane.eterniamod.domain.GuildService.PLACE_STATIONS : PLACE;
    }
    public static boolean allows(Owner property,UUID attachedGuild,Owner custody,boolean plotPermission,UUID currentGuild,boolean reservePermission){
        if(property==null||custody==null||!plotPermission)return false;
        if(custody.kind()==Owner.Kind.PLAYER)return custody.equals(property);
        if(custody.kind()!=Owner.Kind.GUILD||!custody.id().equals(currentGuild)||!reservePermission)return false;
        return custody.equals(property)||property.kind()==Owner.Kind.PLAYER&&custody.id().equals(attachedGuild);
    }
    public static boolean can(EterniaModPlugin plugin,HubPlotRecord plot,UUID actor,Owner custody,String capability){return plugin.getServices().batch(()->canInBatch(plugin,plot,actor,custody,capability));}
    private static boolean canInBatch(EterniaModPlugin plugin,HubPlotRecord plot,UUID actor,Owner custody,String capability){
        UUID guild=plugin.getServices().guilds().membership(actor).map(m->m.guildId()).orElse(null);
        boolean reserve=custody!=null&&custody.kind()==Owner.Kind.GUILD&&plugin.getServices().guilds().can(actor,custody.id(),RESERVE);
        return allows(HousingAccess.owner(plot),plot.getAttachedGuildUuid(),custody,HousingAccess.can(plugin,plot,actor,capability),guild,reserve);
    }
    /** {@link #can} from committed records kept in memory: no storage, safe on a world thread. For checks before a
     * placement starts; the placement itself is authorized again against storage when it is saved. */
    public static boolean canNow(EterniaModPlugin plugin,HubPlotRecord plot,UUID actor,Owner custody,String capability){
        var services=plugin.getServices();
        var membership=services.guilds().membershipsNow(java.util.List.of(actor)).get(actor);
        UUID guild=membership==null?null:membership.guildId();
        boolean reserve=custody!=null&&custody.kind()==Owner.Kind.GUILD&&services.guilds().canNow(actor,custody.id(),RESERVE);
        return allows(HousingAccess.owner(plot),plot.getAttachedGuildUuid(),custody,HousingAccess.canNow(plugin,plot,actor,capability),guild,reserve);
    }
    private record PreviewKey(UUID property,Owner owner,UUID attached,UUID actor,Owner custody,String capability) {}
    /** Advisory positioning only. Final placement and packing use can/require. */
    public static boolean previewCan(EterniaModPlugin plugin,HubPlotRecord plot,UUID actor,Owner custody,String capability){
        return plugin.getServices().readView(new PreviewKey(plot.getPlotId(),HousingAccess.owner(plot),plot.getAttachedGuildUuid(),actor,custody,capability),java.time.Duration.ofSeconds(5),()->can(plugin,plot,actor,custody,capability));
    }
    public static void require(EterniaModPlugin plugin,HubPlotRecord plot,UUID actor,Owner custody,String capability){
        if(!can(plugin,plot,actor,custody,capability))throw new IllegalStateException("Current plot permission, guild membership and guild build-inventory permission are required for this inventory source");
    }
}
