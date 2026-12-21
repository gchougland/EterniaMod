package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.ui.IllustratedMenuPage;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.protocol.packets.interface_.Page;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

/** Travel picker opened by public portals and unlocked home teleporters. */
public final class WorldDestinationsMenu {
    private WorldDestinationsMenu() {}
    public static void open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        open(plugin,ref,store,player,(r,s)->{});
    }
    static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,java.util.function.BiConsumer<Ref<EntityStore>,Store<EntityStore>> guard) {
        guard.accept(ref,store);
        if (!plugin.getTravel().canUseTravel(ref, store, player.getUuid())) {
            player.sendMessage(Message.raw("Stand at a public portal or inside your plot with Home Waygate unlocked."));
            return;
        }
        String current = store.getExternalData().getWorld().getName();
        var choices = new ArrayList<IllustratedMenuPage.Card>();
        plugin.getInfrastructure().worlds().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            String id = entry.getKey();
            var destination = entry.getValue();
            // Adventure worlds fall back to their own spawn, so they need no authored arrival.
            // A housing world is reached at the player's plot or its first town, so either will do.
            if (id.equals(current) || destination.arrival() == null && !destination.role().equals("adventure")
                && !(destination.role().equals("housing") && !com.hexvane.eterniamod.town.TownRoadNetwork.portalTownsIn(id).isEmpty()) || Universe.get().getWorld(id) == null) return;
            choices.add(new IllustratedMenuPage.Card(WorldDisplayNames.name(id), description(destination), image(destination.role()), "Travel", (r, s) -> {
                guard.accept(r,s);
                // The travel service rechecks access and availability when the player clicks.
                plugin.getTravel().selectWorld(player, id);
                var component = s.getComponent(r, Player.getComponentType());
                if (component != null) component.getPageManager().setPage(r, s, Page.None);
            }));
        });
        addRandomSpot(plugin, current, player, guard, choices);
        // This world's portal towns, except the one the player is standing in; and this world's own square.
        var here = store.getComponent(ref, com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
        double hx = here == null ? 0 : here.getPosition().x, hz = here == null ? 0 : here.getPosition().z;
        var world = store.getExternalData().getWorld();
        var plan = plugin.getInfrastructure().world(current).orElse(null);
        var towns = com.hexvane.eterniamod.town.TownRoadNetwork.portalTownsIn(current);
        if (plan != null && plan.arrival() != null && !towns.isEmpty()
            // A town or platform that holds the arrival is listed by its own name below.
            && towns.stream().noneMatch(t -> t.plaza().contains((int) Math.floor(plan.arrival().x()), (int) Math.floor(plan.arrival().z()))) && Math.hypot(plan.arrival().x() - hx, plan.arrival().z() - hz) > 120) {
            var arrival = plan.arrival();
            choices.addFirst(new IllustratedMenuPage.Card(WorldDisplayNames.name(current) + " square", "Return to the heart of " + WorldDisplayNames.name(current) + ".", image(plan.role()), "Travel", (r, s) -> {
                guard.accept(r,s);
                plugin.getTravel().stepTo(player, world, new org.joml.Vector3d(arrival.x(), arrival.y(), arrival.z()));
                var c = s.getComponent(r, Player.getComponentType());
                if (c != null) c.getPageManager().setPage(r, s, Page.None);
            }));
        }
        for (var town : towns) {
            if (Math.hypot(town.centerX() - hx, town.centerZ() - hz) < 80) continue;
            String where = plan != null && plan.role().equals("adventure") ? "Another portal in " + WorldDisplayNames.name(current) + ". Step through to its platform."
                : "A portal town in " + WorldDisplayNames.name(current) + ". Step through to its portal square.";
            choices.add(new IllustratedMenuPage.Card(town.name(), where, image(plan == null ? "housing" : plan.role()), "Travel", (r, s) -> {
                guard.accept(r,s);
                plugin.getTravel().stepTo(player, world, new org.joml.Vector3d(town.x(), town.y(), town.z()));
                var c = s.getComponent(r, Player.getComponentType());
                if (c != null) c.getPageManager().setPage(r, s, Page.None);
            }));
        }
        var component = store.getComponent(ref, Player.getComponentType());
        if (component != null) IllustratedMenuPage.open(ref,store,player,"Travel","WHERE WILL YOU GO NEXT?","You are in " + WorldDisplayNames.name(current) + ". Choose a destination to step through the Waygate.",choices);
    }
    static void addRandomSpot(EterniaModPlugin plugin, String current, PlayerRef player,
            java.util.function.BiConsumer<Ref<EntityStore>, Store<EntityStore>> guard, List<IllustratedMenuPage.Card> choices) {
        if (RandomTeleport.available(plugin, current)) {
            String name = WorldDisplayNames.name(current);
            choices.add(new IllustratedMenuPage.Card("Random spot in " + name,
                "Land somewhere new on the surface of " + name + ". First trip free, then " + com.hexvane.eterniamod.domain.TravelService.RANDOM_PRICE + " Coins per trip.",
                image("adventure"), "Go", (r, s) -> {
                    guard.accept(r, s);
                    var c = s.getComponent(r, Player.getComponentType());
                    if (c != null) c.getPageManager().setPage(r, s, Page.None);
                    RandomTeleport.go(plugin, r, s, player, current);
                }));
        }
    }

    static String description(com.hexvane.eterniamod.housing.HousingInfrastructure.WorldPlan plan){
        if (!plan.description().isBlank()) return plan.description();
        return switch(plan.role().toLowerCase(java.util.Locale.ROOT)){
        case "hub" -> "Meet your neighbors, visit the shops and return to the heart of Eternia.";
        case "housing" -> "Return to your neighborhood, decorate your home and visit friends.";
        case "adventure", "wilderness", "survival" -> "Explore the world, gather resources and make your next discovery.";
        default -> "Step into this world and see what awaits on the other side.";
    };}
    private static String image(String role){return "EterniaMod/Icons/"+switch(role.toLowerCase(java.util.Locale.ROOT)){
        case "hub" -> "guild";case "housing" -> "housing";case "adventure", "wilderness", "survival" -> "worlds";default -> "worlds";
    }+".png";}

}
