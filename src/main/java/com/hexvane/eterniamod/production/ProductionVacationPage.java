package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.Owner;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Buying a Vacation: stations keep earning for 7 days instead of 3 after the owner leaves. Coins are taken on the
 * production worker; this page only shows the answer once it comes back to the world thread.
 */
final class ProductionVacationPage extends EterniaInteractiveCustomUIPage<ProductionVacationPage.Data> {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private final ProductionRuntime runtime;
    private boolean paying;
    private String status = "";

    private ProductionVacationPage(ProductionRuntime runtime, PlayerRef player) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.runtime = runtime;
    }

    /** World thread. */
    static void open(ProductionRuntime runtime, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        Player component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().openCustomPage(ref, store, new ProductionVacationPage(runtime, player));
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/ProductionVacation.ui");
        var quote = runtime.vacationQuote(playerRef.getUuid());
        long now = System.currentTimeMillis();
        int days = (int) Math.round(runtime.idle.vacationDays()), usual = (int) Math.round(runtime.idle.stopDays());
        c.set("#VacationItem.ItemId", "Deco_Lantern");
        c.set("#VacationText.TextSpans", Message.raw("Your stations keep working for " + days + " days, even if you do not come back. Usually they rest after " + usual + "."));
        c.set("#Covers.TextSpans", Message.raw(quote.stations() == 1 ? "Your station" : "All " + quote.stations() + " of your stations"));
        c.set("#Lasts.TextSpans", Message.raw(quote.activeUntil() > now ? "Until " + DATE.format(Instant.ofEpochMilli(quote.activeUntil()))
            : "From now until " + DATE.format(Instant.ofEpochMilli(quote.until()))));
        c.set("#NextVacation.TextSpans", Message.raw(quote.nextAt() > now ? "From " + DATE.format(Instant.ofEpochMilli(quote.nextAt()))
            : "Once every " + Math.round(runtime.idle.vacationCooldownDays()) + " days"));
        c.set("#Price.TextSpans", Message.raw(ProductionMath.format(quote.price()) + " Coins"));
        boolean can = quote.available(now) && quote.stations() > 0 && !paying;
        c.set("#VacationStatus.TextSpans", Message.raw(!status.isEmpty() ? status
            : quote.activeUntil() > now ? "You are on vacation."
            : quote.stations() == 0 ? "Place a station first." : ""));
        c.set("#StartVacation.Disabled", !can);
        c.set("#StartVacation.Text", paying ? "Paying" : "Start vacation");
        e.addEventBinding(CustomUIEventBindingType.Activating, "#NotNow", new EventData().append("Action", "Close"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#StartVacation", new EventData().append("Action", "Start"), false);
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        var world = store.getExternalData().getWorld();
        world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            if (data.action.equals("Close")) { ProductionJournalPage.open(ref, store, playerRef); return; }
            if (!data.action.equals("Start") || paying) return;
            paying = true;
            rebuild();
            var services = runtime.plugin.getServices();
            var owner = Owner.player(playerRef.getUuid());
            long price = runtime.idle.vacationCoins();
            runtime.startVacation(playerRef.getUuid(), receipt -> services.economy().spend(owner, price, receipt))
                .handle((refusal, error) -> error != null ? "The vacation could not be bought. Try again soon." : refusal)
                .thenAccept(refusal -> world.execute(() -> {
                    paying = false;
                    if (isDismissed() || !ref.isValid()) return;
                    if (refusal == null) {
                        ProductionActions.sound(playerRef, "SFX_Discovery_Z1_Short");
                        ProductionHud.banner(playerRef, "VACATION", "Your stations keep working for " + Math.round(runtime.idle.vacationDays()) + " days", 4);
                        status = "Have a good trip!";
                    } else status = refusal;
                    rebuild();
                }));
        });
    }

    public static final class Data {
        public String action;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add().build();
    }
}
