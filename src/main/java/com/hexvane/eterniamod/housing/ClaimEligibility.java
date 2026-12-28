package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.domain.*;
import java.util.UUID;

/**
 * Immutable account-only preview data. Loading this never touches a world or native entity. An owner may hold several
 * plots: {@code slot} is the plot the next claim works on (their oldest packed plot, which is set down again) or null
 * for a new plot; {@code plots} is how many they hold and {@code busy} whether one is part way through a move.
 */
record ClaimEligibility(UUID actor,HousingRules.Scope scope,boolean paid,UUID guild,Owner owner,
                        HousingService.Slot slot,HousingService.ClaimLocation location,
                        boolean canClaim,boolean hasUpgrade,int members,int plots,boolean busy, java.util.Set<UUID> propertyIds,
                        java.util.Map<String,Integer> standing,boolean fromOpen,long extraPlots) {
    static ClaimEligibility load(EterniaServices services,UUID actor,HousingRules.Scope scope,boolean paid){
        return load(services,actor,scope,paid,null);
    }
    static ClaimEligibility load(EterniaServices services,UUID actor,HousingRules.Scope scope,boolean paid,UUID packedOperation){
        return services.batch(()->{
            UUID guild=scope==HousingRules.Scope.PUBLIC?null:services.guilds().membership(actor).map(GuildService.Membership::guildId).orElse(null);
            Owner owner=scope==HousingRules.Scope.GUILD_ROOT&&guild!=null?Owner.guild(guild):Owner.player(actor);
            var held=services.housing().properties(owner);var all=held.stream().map(HousingService.Property::slot).toList();
            var slot=HousingService.packedSlot(all,packedOperation).orElse(null);
            boolean busy=all.stream().anyMatch(s->s.state()!=HousingService.State.PACKED&&s.state()!=HousingService.State.ACTIVE);
            var location=slot==null?null:held.stream().filter(p->p.slot().equals(slot)).findFirst().map(HousingService.Property::location).orElse(null);
            // The guild's first plot is claimed by whoever may claim for it; later ones are bought with guild Crowns.
            boolean canClaim=scope!=HousingRules.Scope.GUILD_ROOT||guild!=null&&(services.guilds().can(actor,guild,"housing.claim")||!all.isEmpty()&&services.guilds().can(actor,guild,GuildCrownService.SPEND));
            boolean upgraded=!paid||services.ownership().owns(owner,scope==HousingRules.Scope.GUILD_ROOT?"eternia:plot/guild_64":"eternia:plot/personal_32");
            int members=scope==HousingRules.Scope.GUILD_ROOT&&guild!=null?services.guilds().roster(actor).size():0;
            var standing=new java.util.HashMap<String,Integer>();
            for(var p:held)if(p.slot().state()!=HousingService.State.PACKED&&p.location()!=null)standing.merge(p.location().worldId(),1,Integer::sum);
            boolean fromOpen=location==null||services.housing().takesPlots(location.worldId());
            // Extra plots only matter at the limit, so nobody else pays for the read.
            boolean full=all.size()>=com.hexvane.eterniamod.hexplots.PlotRules.current().tier(owner.kind()==Owner.Kind.GUILD).maxPlots();
            long extra=full?services.ownership().available(Owner.player(actor),scope==HousingRules.Scope.GUILD_ROOT?RankRewards.GUILD_PLOT:RankRewards.PLOT):0;
            return new ClaimEligibility(actor,scope,paid,guild,owner,slot,location,canClaim,upgraded,members,all.size(),busy,all.stream().map(HousingService.Slot::propertyId).collect(java.util.stream.Collectors.toUnmodifiableSet()),java.util.Map.copyOf(standing),fromOpen,extra);
        });
    }
    boolean matches(HousingRules.Scope wantedScope,boolean wantedPaid){return scope==wantedScope&&paid==wantedPaid;}
    /** Whether the plot this claim is about, new or packed, may stand in {@code world} beside the owner's others. */
    boolean roomIn(String world){
        var rules=com.hexvane.eterniamod.hexplots.PlotRules.current();boolean guildPlot=owner.kind()==Owner.Kind.GUILD;int there=standing.getOrDefault(world,0);
        return slot==null?rules.roomForNew(guildPlot,there):rules.roomForPacked(guildPlot,there,world,location==null?world:location.worldId(),fromOpen);
    }
    /** Hex form of {@link #check}: account level reasons a hex claim is refused before any land rule, or null. */
    com.hexvane.eterniamod.hexplots.HexClaimRules.Result checkCells(com.hexvane.eterniamod.hexplots.PlotCells cells,String world){
        if(busy)return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.RECOVERY);
        if(scope==HousingRules.Scope.GUILD_MEMBER)return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.ANCHOR);
        var tier=com.hexvane.eterniamod.hexplots.PlotRules.current().tier(owner.kind()==Owner.Kind.GUILD);
        if(slot==null&&extraPlots<1&&plots>=tier.maxPlots())return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(owner.kind()==Owner.Kind.GUILD?com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.GUILD_PLOT_LIMIT:com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.PLOT_LIMIT,tier.maxPlots());
        if(!roomIn(world))return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.inWorld(owner.kind()==Owner.Kind.GUILD);
        if(location!=null&&(location.cells()==null||location.cells().size()!=cells.size() || !location.cells().lattice().equals(cells.lattice())))return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.RESTORE_SHAPE);
        if(!canClaim)return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.PERMISSION);
        if(slot==null&&!hasUpgrade)return com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.UPGRADE);
        return null;
    }
    /** The hex rule kind for this claim scope. */
    com.hexvane.eterniamod.hexplots.HexClaimRules.Kind hexKind(){return HexClaimCheck.kind(scope);}
    HousingRules.Result check(PlotRect rect,String world){
        if(busy)return new HousingRules.Result(false,"slot","Your plot needs recovery. Open Home in your Journal to see it.");
        if(slot==null&&extraPlots<1&&plots>=com.hexvane.eterniamod.hexplots.PlotRules.current().tier(owner.kind()==Owner.Kind.GUILD).maxPlots())return new HousingRules.Result(false,"slot","You already have the most plots you can have.");
        if(!roomIn(world))return new HousingRules.Result(false,"slot",com.hexvane.eterniamod.hexplots.HexClaimRules.Result.inWorld(owner.kind()==Owner.Kind.GUILD).message());
        if(location!=null&&(rect.width()<location.width()||rect.depth()<location.depth()||(rect.width()-location.width())%2!=0||(rect.depth()-location.depth())%2!=0))return new HousingRules.Result(false,"restoreSize","Choose your packed plot's size or a larger size that fits its contents.");
        if(!canClaim)return new HousingRules.Result(false,"permission","Your guild role cannot claim a guild plot.");
        if(!hasUpgrade)return new HousingRules.Result(false,"upgrade","Unlock the larger plot size before claiming it.");
        return null;
    }
}
