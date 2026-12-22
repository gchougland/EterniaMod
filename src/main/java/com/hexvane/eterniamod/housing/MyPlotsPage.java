package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.runtime.WorkerPools;
import java.util.concurrent.*;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

/** Account-level property directory; finding or packing a plot never requires standing inside it. */
public final class MyPlotsPage {
    private record Property(Owner owner,HousingService.Slot slot,HousingService.ClaimLocation location,int number,boolean voucher,String customName) {
        String displayName() {
            return customName.isEmpty() ? (owner.kind()==Owner.Kind.GUILD ? "Guild plot " : "Plot ") + number : customName;
        }
    }
    /** Everything the page shows, read together off the world thread: the plots, unfinished work per owner and move credits. */
    private record Loaded(List<Property> directory,Set<Owner> unfinished,Map<Owner,Long> moveCredits) {}
    /** Storage reads for this page; never a world thread. */
    private static final WorkerPools.Key<ExecutorService> WORK =
        new WorkerPools.Key<>("MyPlotsPage", () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon(true).name("eternia-my-plots").factory()));
    private static final Map<UUID, CompletableFuture<Loaded>> loading = new HashMap<>();
    private MyPlotsPage() {}
    private static String hexagons(int count){return count==1?"1 hexagon":count+" hexagons";}
    /** World thread. Reads the player's plots on the page worker, then opens the page back on this world. */
    public static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        boolean hexWorld = com.hexvane.eterniamod.claimmap.ClaimMapRoutes.inHexWorld(store);
        ChoicePage.openLoading(ref, store, player, "My plots",
            "Find your land, restore a packed home, or review moving it. Choose new hexagons in a housing world.",
            () -> directory(plugin, player.getUuid()), loaded -> plotChoices(plugin, player, loaded, hexWorld));
    }

    public static void chooseForMove(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store,
                                     PlayerRef player, boolean guild, boolean move) {
        ChoicePage.openLoading(ref, store, player, move ? "Choose a plot to move" : "Choose a plot to pack",
            "Choose a placed plot. " + (plugin.getFreeMoves().on() ? "Moving is free right now." : "Each " + (move ? "move" : "pack") + " uses one move credit."),
            () -> directory(plugin, player.getUuid()), loaded -> moveChoices(plugin, player, loaded, guild, move));
    }

    private static synchronized CompletableFuture<Loaded> directory(EterniaModPlugin plugin, UUID id) {
        var pending = loading.get(id);
        if (pending != null && !pending.isDone()) return pending;
        try {
            var request = CompletableFuture.supplyAsync(() -> load(plugin, id), WORK.get());
            loading.put(id, request);
            request.whenComplete((result, failure) -> {
                synchronized (MyPlotsPage.class) { loading.remove(id, request); }
                if (failure != null) plugin.getLogger().atWarning().withCause(failure).log("My plots could not load");
            });
            return request;
        } catch (RejectedExecutionException busy) { return CompletableFuture.failedFuture(busy); }
    }

    private static List<ChoicePage.Choice> moveChoices(EterniaModPlugin plugin, PlayerRef player, Loaded loaded, boolean guild, boolean move) {
        var choices = new ArrayList<ChoicePage.Choice>();
        for (var entry : loaded.directory()) {
            if ((entry.owner().kind() == Owner.Kind.GUILD) != guild || entry.slot() == null
                || entry.slot().state() != HousingService.State.ACTIVE || entry.location() == null) continue;
            String name = entry.displayName();
            var place = entry.location();
            String label = name + " · " + com.hexvane.eterniamod.runtime.WorldDisplayNames.name(place.worldId())
                + " · X " + place.minX() + ", Z " + place.minZ();
            choices.add(new ChoicePage.Choice(label, "Choose", (r,s) ->
                confirmMove(plugin, r, s, player, entry, name, loaded.moveCredits().getOrDefault(entry.owner(),0L), move)));
        }
        return choices;
    }

    private static void confirmMove(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player,
                                    Property entry, String name, long credits, boolean move) {
        String action = move ? "Move" : "Pack";
        boolean free = plugin.getFreeMoves().on();
        ChoicePage.open(ref, store, player, action + " " + name + "?",
            (free ? "This is free right now." : "This uses one move credit. You have " + credits + ".") + " Your house and belongings are saved. "
                + (move ? "Choose a new site after packing." : "Open Home in your Journal to place it again."),
            List.of(new ChoicePage.Choice(name + (free ? " · Free" : " · Use one move credit"), "Confirm", (r,s) -> {
                var world = Universe.get().getWorld(entry.location().worldId());
                if (world == null) { player.sendMessage(Message.raw("This plot's world is unavailable.")); return; }
                world.execute(() -> plugin.getPlotMover().request(world, entry.slot().propertyId(), player, move));
            })));
    }

    /** Page worker. One transaction for everything the page and its buttons show. */
    private static Loaded load(EterniaModPlugin plugin,UUID player) {
        var services=plugin.getServices();
        return services.batch(()->{
            var owners=new ArrayList<Owner>();owners.add(Owner.player(player));services.guilds().membership(player).ifPresent(m->owners.add(Owner.guild(m.guildId())));
            // Every plot each owner holds, oldest first, then a row to claim another while the owner may.
            var out=new ArrayList<Property>();var rules=com.hexvane.eterniamod.hexplots.PlotRules.current();
            for(var owner:owners){
                var held=services.housing().propertiesNow(owner);int n=0;
                for(var p:held)out.add(new Property(owner,p.slot(),p.location(),++n,false,p.name()));
                if(held.size()<rules.tier(owner.kind()==Owner.Kind.GUILD).maxPlots()&&held.stream().noneMatch(p->p.slot().state()==HousingService.State.PACKED)){
                    boolean guild=owner.kind()==Owner.Kind.GUILD;
                    boolean voucher=rules.plotPrice(guild,held.size())>0&&services.ownership().available(Owner.player(player),guild?com.hexvane.eterniamod.domain.RankRewards.GUILD_PLOT:com.hexvane.eterniamod.domain.RankRewards.PLOT)>0;
                    out.add(new Property(owner,null,null,held.size(),voucher,""));
                }
            }
            var unfinished=new HashSet<Owner>();
            for(var owner:owners)if(services.journal().hasHousingLockNow(owner))unfinished.add(owner);
            var credits=new HashMap<Owner,Long>();
            for(var owner:owners)credits.put(owner,services.ownership().available(owner,HousingService.MOVE_CREDIT));
            return new Loaded(List.copyOf(out),Set.copyOf(unfinished),Map.copyOf(credits));
        });
    }

    /** World thread. Builds the page from what {@link #load} read; no storage here. */
    private static List<ChoicePage.Choice> plotChoices(EterniaModPlugin plugin,PlayerRef player,Loaded loaded,boolean hexWorld) {
        var choices=new ArrayList<ChoicePage.Choice>();
        var worlds = plugin.getTravel().housingWorlds();
        var home = plugin.getServices().housing().travelHome(player.getUuid(), worlds).map(p -> p.slot().propertyId());
        var rules=com.hexvane.eterniamod.hexplots.PlotRules.current();
        for(var entry:loaded.directory()) {
            var owner=entry.owner();var slot=entry.slot();var location=entry.location();
            boolean guild=owner.kind()==Owner.Kind.GUILD;
            String name=entry.displayName();
            if(slot==null){
                if (!hexWorld) continue;
                long price=rules.plotPrice(guild,entry.number());
                boolean voucher=entry.voucher();
                String label=entry.number()==0?(guild?"Guild plot · Not claimed yet":"Your plot · Not claimed yet")
                    :voucher?(guild?"Another guild plot · Free with your guild plot voucher":"Another plot · Free with your plot voucher")
                    :(guild?"Another guild plot · ":"Another plot · ")+String.format(java.util.Locale.ROOT,"%,d",price)+" Crowns"+(guild?" from the guild":"");
                choices.add(new ChoicePage.Choice(label,"Choose a plot",(r,s)->com.hexvane.eterniamod.claimmap.ClaimMapRoutes.claimNew(plugin,r,s,player,guild)));
                continue;
            }
            String where=location==null?"Location unavailable":location.cells()!=null?com.hexvane.eterniamod.runtime.WorldDisplayNames.name(location.worldId())+" · "+hexagons(location.cells().size()):com.hexvane.eterniamod.runtime.WorldDisplayNames.name(location.worldId())+" · X "+location.minX()+" to "+(location.minX()+location.width()-1)+", Z "+location.minZ()+" to "+(location.minZ()+location.depth()-1);
            boolean isHome = home.filter(slot.propertyId()::equals).isPresent();
            choices.add(new ChoicePage.Choice(name+(isHome?" · Home":"")+" · "+slot.state()+"\n"+where,"Manage",(r,s)->{
                var actions=new ArrayList<ChoicePage.Choice>();
                if (!guild) actions.add(new ChoicePage.Choice("Choose the name shown on the map and leaderboard","Name plot",
                    (rr,ss)->PlotNamePage.open(plugin,rr,ss,player,slot.propertyId(),entry.customName())));
                if(loaded.unfinished().contains(owner))actions.add(new ChoicePage.Choice("Something on your plot did not finish. Fix it now to unlock your plot. Nothing will be lost.","Fix my plot",(rr,ss)->{
                    PropRecoveryMenu.open(plugin,rr,ss,player,slot.propertyId());
                }));
                if(slot.state()==HousingService.State.ACTIVE){
                    if(!guild && !isHome && location!=null && worlds.contains(location.worldId()))
                        actions.add(new ChoicePage.Choice("Return here when you type /home","Set as home",(rr,ss)->plugin.getTravel().setTravelHome(player,slot.propertyId())));
                    if (!guild && location != null && worlds.contains(location.worldId()))
                        actions.add(new ChoicePage.Choice("Travel to this plot from anywhere","Go to plot",(rr,ss)->plugin.getTravel().goToOwnPlot(player,slot.propertyId())));
                    else actions.add(new ChoicePage.Choice("Travel to the edge of this plot from a public travel point","Locate plot",(rr,ss)->plugin.getTravel().visitPlot(player,slot.propertyId())));
                    if(location!=null&&location.cells()!=null)actions.add(new ChoicePage.Choice("Grow your plot by one hexagon beside it. Your first hexagons of each kind are free; more cost Crowns.","Add a hexagon",(rr,ss)->{
                        if(!ss.getExternalData().getWorld().getName().equals(location.worldId())||!com.hexvane.eterniamod.claimmap.ClaimMapRoutes.expand(plugin,rr,ss,player,slot.propertyId()))
                            player.sendMessage(Message.raw("Go to "+com.hexvane.eterniamod.runtime.WorldDisplayNames.name(location.worldId())+" to add a hexagon to this plot."));
                    }));
                    if (location != null) {
                        long credits = loaded.moveCredits().getOrDefault(owner, 0L);
                        actions.add(new ChoicePage.Choice(plugin.getFreeMoves().on() ? "Choose a new site for free" : "Choose a new site using one move credit", "Move plot",
                            (rr,ss) -> confirmMove(plugin,rr,ss,player,entry,name,credits,true)));
                        actions.add(new ChoicePage.Choice(plugin.getFreeMoves().on() ? "Save this plot for later for free" : "Save this plot for later using one move credit", "Pack plot",
                            (rr,ss) -> confirmMove(plugin,rr,ss,player,entry,name,credits,false)));
                    }
                }else if(slot.state()==HousingService.State.PACKED)actions.add(new ChoicePage.Choice("Restore your saved plot in a new location","Place packed plot",(rr,ss)->{
                    if(location!=null && location.isHex())com.hexvane.eterniamod.claimmap.ClaimMapRoutes.restore(plugin,rr,ss,player,guild,slot.operationId());
                    else player.sendMessage(Message.raw("Ask staff to help restore this saved plot."));
                }));
                ChoicePage.open(r,s,player,name,where+"\n"+(slot.state()==HousingService.State.ACTIVE?"The land is already claimed, even if a house has not been placed yet.":slot.state()==HousingService.State.PACKED?"Choose Place packed plot to set it down again.":"State: "+slot.state()+". Unfinished operations retain your belongings; an administrator can inspect operation "+slot.operationId()+"."),actions);
            }));
        }
        return choices;
    }
}
