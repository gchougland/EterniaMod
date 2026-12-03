package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.*;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.protocol.packets.interface_.*;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.builder.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.UUID;

final class PlotNamePage extends EterniaInteractiveCustomUIPage<PlotNamePage.Data> {
    private final EterniaModPlugin plugin;
    private final UUID plot;
    private final String original;
    private String draft;
    private String status = "";
    private boolean saving;

    private PlotNamePage(EterniaModPlugin plugin, PlayerRef player, UUID plot, String original) {
        super(player, CustomPageLifetime.CanDismiss, Data.CODEC);
        this.plugin = plugin;
        this.plot = plot;
        this.original = original;
        this.draft = original;
    }

    static void open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, UUID plot, String original) {
        var component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().openCustomPage(ref,store,new PlotNamePage(plugin,player,plot,original));
    }

    @Override public void build(Ref<EntityStore> ref, UICommandBuilder ui, UIEventBuilder events, Store<EntityStore> store) {
        ui.append("EterniaMod/PlotName.ui");
        ui.set("#Name.Value",draft);
        boolean refused = !saving && !status.isEmpty();
        ui.set("#Refusal.Visible", refused);
        var message = com.hypixel.hytale.server.core.Message.raw(status);
        ui.set("#Status.TextSpans", refused ? message.color("#ffa36b").bold(true) : message);
        ui.set("#Save.Disabled",saving);
        events.addEventBinding(CustomUIEventBindingType.Activating,"#Save",new EventData().append("Action","Save").append("@Name","#Name.Value"),false);
        events.addEventBinding(CustomUIEventBindingType.Activating,"#Back",new EventData().append("Action","Back"),false);
    }

    @Override public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        var world = store.getExternalData().getWorld();
        world.execute(() -> {
            if (isDismissed() || !ref.isValid() || saving) return;
            if ("Back".equals(data.action)) { MyPlotsPage.open(plugin,ref,store,playerRef); return; }
            if (!"Save".equals(data.action) || data.name == null) return;
            draft = data.name;
            String name = draft;
            UUID actor = playerRef.getUuid();
            saving = true;
            status = "Saving your plot name...";
            rebuild();
            SocialUiBootstrap.supply(plugin.getServices(), () -> {
                plugin.getServices().housing().renamePersonalPlot(actor,plot,original,name);
                return true;
            }).whenComplete((ok,failure) -> {
                if (!world.isAlive()) return;
                world.execute(() -> {
                    if (isDismissed() || !ref.isValid()) return;
                    saving = false;
                    if (failure == null) { MyPlotsPage.open(plugin,ref,store,playerRef); return; }
                    Throwable cause = failure;
                    while (cause.getCause() != null) cause = cause.getCause();
                    status = cause instanceof DomainException ? cause.getMessage() : "Your plot name could not be saved. Try again.";
                    rebuild();
                });
            });
        });
    }

    public static final class Data {
        public String action, name;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class,Data::new)
            .append(new KeyedCodec<>("Action",Codec.STRING),(d,v)->d.action=v,d->d.action).add()
            .append(new KeyedCodec<>("@Name",Codec.STRING),(d,v)->d.name=v,d->d.name).add().build();
    }
}
