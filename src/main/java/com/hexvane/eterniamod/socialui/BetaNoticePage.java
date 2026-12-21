package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.EterniaModPlugin;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;

/**
 * What the beta means for players. It opens by itself after a player joins until they press its button once, and the
 * Journal's Collection tab opens it again at any time.
 */
public final class BetaNoticePage extends EterniaInteractiveCustomUIPage<BetaNoticePage.Data> {
    /** Players shown the notice since they logged in, so closing it does not bring it back on every world change. */
    private static final Set<UUID> SHOWN = ConcurrentHashMap.newKeySet();
    private final boolean fromJournal;

    private BetaNoticePage(PlayerRef player, boolean fromJournal) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.fromJournal = fromJournal;
    }

    /** Shows the notice to a player who has not read it yet. World thread, once their client has settled in. */
    public static void offer(Ref<EntityStore> ref, Store<EntityStore> store) {
        var plugin = EterniaModPlugin.get();
        var player = store.getComponent(ref, PlayerRef.getComponentType());
        var component = store.getComponent(ref, Player.getComponentType());
        if (plugin == null || player == null || component == null) return;
        // The accounts are kept in memory, so this read never waits on storage.
        if (plugin.getServices().accounts().betaNoticeReadNow(player.getUuid())) return;
        // Something else is open: the next world change or login offers it again.
        if (component.getPageManager().getCustomPage() != null || !SHOWN.add(player.getUuid())) return;
        component.getPageManager().openCustomPage(ref, store, new BetaNoticePage(player, false));
    }

    static void openFromJournal(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        var component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().openCustomPage(ref, store, new BetaNoticePage(player, true));
    }

    public static void forget(UUID player) { SHOWN.remove(player); }

    @Override
    public void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder c, @Nonnull UIEventBuilder e, @Nonnull Store<EntityStore> store) {
        c.append("EterniaMod/BetaNotice.ui");
        c.set("#NoticeTitle.TextSpans", Message.translation("eternia_services.beta.title"));
        c.set("#NoticeText.TextSpans", Message.translation("eternia_services.beta.text"));
        c.set("#NoticeButton.TextSpans", Message.translation(fromJournal ? "eternia_services.beta.back" : "eternia_services.beta.accept"));
        e.addEventBinding(CustomUIEventBindingType.Activating, "#NoticeButton", new EventData().append("Action", "Read"), false);
    }

    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Data data) {
        if (!"Read".equals(data.action) || isDismissed()) return;
        store.getExternalData().getWorld().execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            if (fromJournal) { SocialUiBootstrap.openJournal(ref, store, playerRef, EterniaServicesPage.Section.COLLECTION); return; }
            close();
            var plugin = EterniaModPlugin.get();
            var services = plugin.getServices();
            UUID id = playerRef.getUuid();
            SocialUiBootstrap.supply(services, () -> services.accounts().markBetaNoticeRead(id)).whenComplete((saved, failure) -> {
                if (failure != null) plugin.getLogger().atWarning().withCause(failure).log("The beta notice was not saved as read for %s", id);
            });
        });
    }

    public static final class Data {
        public String action;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add().build();
    }
}
