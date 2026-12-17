package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * A station on another player's plot: what it is like, and a button to spy on it. Spying boosts the visitor's own
 * stations for a day and tells the owner. Everything here reads and writes the runtime's memory; saves go to its worker.
 */
final class ProductionSpyPage extends EterniaInteractiveCustomUIPage<ProductionSpyPage.Data> {
    private final ProductionRuntime runtime;
    private final Station station;
    private String status = "";
    private boolean done;

    private ProductionSpyPage(ProductionRuntime runtime, PlayerRef player, Station station) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.runtime = runtime;
        this.station = station;
    }

    /** True when {@code player} could spy on this station: another player's, not one they help run. */
    static boolean spyable(Station station, PlayerRef player) {
        return station.row.owner.startsWith("PLAYER:") && !station.row.owner.equals("PLAYER:" + player.getUuid());
    }

    /** World thread. */
    static void open(ProductionRuntime runtime, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, Station station) {
        Player component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().openCustomPage(ref, store, new ProductionSpyPage(runtime, player, station));
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/ProductionSpy.ui");
        Profession p = runtime.profession(station);
        var view = runtime.view(station);
        var s = view.progress();
        int tier = ProductionMath.tier(runtime.rules, s.level);
        String good = p.good(tier).item();
        var quote = runtime.spyQuote(playerRef.getUuid(), station);
        String owner = quote.targetName();
        int bonus = (int) Math.round(runtime.idle.spyBonus() * 100);

        c.set("#SpyHead.ItemId", good);
        c.set("#SpyKicker.TextSpans", Message.raw("Visiting " + owner + "'s plot"));
        c.set("#SpyTitle.TextSpans", Message.raw(owner + "'s " + p.station()));
        stat(c, 0, p.upgradeItem(tier), "Level " + s.level, p.name());
        stat(c, 1, good, ProductionMath.format(view.rate().perHour()), "Silver Coins an hour");
        stat(c, 2, "Ingredient_Bar_Gold", ProductionMath.format(s.lifetime), "Earned this season");
        c.set("#SpyItem.ItemId", "Deco_Lantern");
        c.set("#SpyOffer.TextSpans", Message.raw("Spy for +" + bonus + "% on all your stations"));
        c.set("#SpyRules.TextSpans", Message.raw("Lasts " + Math.round(runtime.idle.spyHours()) + " hours. Up to " + runtime.idle.spiesDaily()
            + " players a day, each once a week."));
        c.set("#SpyTold.TextSpans", Message.raw(owner + " will be told you visited."));
        c.set("#SpyLeft.TextSpans", Message.raw(quote.left() + " of " + runtime.idle.spiesDaily() + " visits left today"
            + (quote.boosts() > 0 ? "  ·  your boosts: +" + Math.round(quote.bonus() * 100) + "%" : "")));
        c.set("#SpyStatus.TextSpans", Message.raw(!status.isEmpty() ? status : quote.refusal() == null ? "" : quote.refusal()));
        c.set("#SpyNow.Disabled", done || quote.refusal() != null);
        c.set("#SpyNow.Text", done ? "Spied" : "Spy");
        e.addEventBinding(CustomUIEventBindingType.Activating, "#SpyLeave", new EventData().append("Action", "Close"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#SpyView", new EventData().append("Action", "View"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#SpyNow", new EventData().append("Action", "Spy"), false);
    }

    private static void stat(UICommandBuilder c, int i, String item, String value, String label) {
        c.set("#SpyStatItem" + i + ".ItemId", item);
        c.set("#SpyStatValue" + i + ".TextSpans", Message.raw(value));
        c.set("#SpyStatLabel" + i + ".TextSpans", Message.raw(label));
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        var world = store.getExternalData().getWorld();
        world.execute(() -> {
            if (isDismissed() || !ref.isValid() || !station.row.placed) return;
            switch (data.action) {
                case "Close" -> close();
                case "View" -> ProductionStationPage.openScreen(runtime, ref, store, playerRef, station, false);
                case "Spy" -> {
                    if (done) return;
                    String refusal = runtime.spy(playerRef.getUuid(), playerRef.getUsername(), station);
                    if (refusal == null) {
                        done = true;
                        status = "Your stations earn +" + Math.round(runtime.idle.spyBonus() * 100) + "% more for "
                            + Math.round(runtime.idle.spyHours()) + " hours.";
                        ProductionActions.sound(playerRef, "SFX_Discovery_Z1_Short");
                        ProductionHud.banner(playerRef, "SPIED", "Your stations are boosted", 3);
                    } else status = refusal;
                    rebuild();
                }
                default -> { }
            }
        });
    }

    public static final class Data {
        public String action;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add().build();
    }
}
