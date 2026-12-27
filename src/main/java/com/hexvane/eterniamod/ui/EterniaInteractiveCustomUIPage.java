package com.hexvane.eterniamod.ui;

import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPage;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.pages.CustomUIPage;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Blocks {@link #rebuild()} and {@link #sendUpdate} after {@link #onDismiss} and when another custom page is active,
 * so scheduled world tasks cannot push UI deltas to the wrong client surface.
 */
public abstract class EterniaInteractiveCustomUIPage<T> extends InteractiveCustomUIPage<T> {
    private static final com.hypixel.hytale.logger.HytaleLogger LOGGER = com.hypixel.hytale.logger.HytaleLogger.forEnclosingClass();
    private record WalletKey(java.util.UUID actor) {}
    private record Wallet(long coins,long crowns) {}
    private volatile boolean dismissed;
    private final PageUpdateQueue updates = new PageUpdateQueue();
    private final String homeEvent = java.util.UUID.randomUUID().toString();
    /** What the player's screen holds, so a change can be sent without redrawing it. Owned by the world thread. */
    private PageTree screen;
    private Object lastPart;
    private Object lastList;
    /** What each part of the page with its own scroll bar showed last, by selector. */
    private final java.util.Map<String, Object> lastContents = new java.util.HashMap<>();
    private final java.util.List<String> startAtTop = new java.util.ArrayList<>();
    private long walletRequest;
    private Long walletCoins,walletCrowns;

    /** Load balances away from the world tick, and reject replies from an older page build. */
    protected final void showWallet(UICommandBuilder commands,Ref<EntityStore> ref,Store<EntityStore> store) {
        commands.append("#CurrencyWallet","EterniaMod/Wallet.ui");
        CurrencyUi.wallet(commands,walletCoins,walletCrowns);
        refreshWallet(ref,store);
    }

    protected final void refreshWallet(Ref<EntityStore> ref,Store<EntityStore> store) {
        var plugin=com.hexvane.eterniamod.EterniaModPlugin.get();
        if(playerRef==null||ref==null||store==null||plugin==null)return;
        long request=++walletRequest;var services=plugin.getServices();var actor=playerRef.getUuid();var world=store.getExternalData().getWorld();
        com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(services,()->services.readView(new WalletKey(actor),java.time.Duration.ofSeconds(1),()->new Wallet(services.economy().balance(com.hexvane.eterniamod.domain.Owner.player(actor)).available(),services.premium().balance(actor).available())))
            .whenComplete((balance,error)->{
                if(dismissed)return;
                try {world.execute(()->{
                    if(dismissed||request!=walletRequest||!ref.isValid())return;
                    var player=store.getComponent(ref,Player.getComponentType());
                    if(player==null||player.getPageManager().getCustomPage()!=this)return;
                    var update=new UICommandBuilder();
                    if(error==null){walletCoins=balance.coins();walletCrowns=balance.crowns();CurrencyUi.wallet(update,walletCoins,walletCrowns);}
                    else {update.set("#WalletCoins.Text","Coins: unavailable");update.set("#WalletCrowns.Text","Crowns: unavailable");}
                    sendUpdate(update,null,false);
                });}catch(RuntimeException ignored){/* World is closing. */}
            });
    }

    protected final void bindHome(UIEventBuilder events) {
        events.addEventBinding(com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType.Activating,
            "#MenuHome", new com.hypixel.hytale.server.core.ui.builder.EventData().append("EterniaHome", homeEvent), false);
    }

    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, String rawData) {
        var data = org.bson.BsonDocument.parse(rawData);
        if (data.containsKey(PageTree.UNBOUND)) return;
        if (!data.containsKey("EterniaHome")) { super.handleDataEvent(ref, store, rawData); return; }
        if (!data.get("EterniaHome").equals(new org.bson.BsonString(homeEvent))) return;
        store.getExternalData().getWorld().execute(() -> {
            if (dismissed || !ref.isValid()) return;
            var player = store.getComponent(ref, Player.getComponentType());
            var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
            if (player == null || plugin == null || player.getPageManager().getCustomPage() != this) return;
            // Normal page dismissal preserves placement drafts and releases preview/camera ownership.
            com.hexvane.eterniamod.socialui.SocialUiBootstrap.open(ref, store, playerRef,
                plugin.getServices(), plugin.getMenuActions(), com.hexvane.eterniamod.socialui.EterniaServicesPage.Section.GREETER);
        });
    }

    public EterniaInteractiveCustomUIPage(
        @Nonnull PlayerRef playerRef, @Nonnull CustomPageLifetime lifetime, @Nonnull BuilderCodec<T> eventDataCodec
    ) {
        super(playerRef, lifetime, eventDataCodec);
    }

    private java.util.function.BiConsumer<Ref<EntityStore>,Store<EntityStore>> returnAction;
    public EterniaInteractiveCustomUIPage<T> withReturnFrom(CustomUIPage parent){returnAction=ChoicePage.returnAction(parent);return this;}
    protected boolean hasReturnPage(){return returnAction!=null;}
    protected void returnOrClose(Ref<EntityStore> ref,Store<EntityStore> store){if(returnAction!=null)returnAction.accept(ref,store);else close();}

    protected boolean isDismissed() {
        return dismissed;
    }

    @Override
    public void onDismiss(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        dismissed = true;
        super.onDismiss(ref, store);
    }

    @Override
    protected void rebuild() {
        if (dismissed) {
            return;
        }
        Ref<EntityStore> ref = this.playerRef.getReference();
        if (ref == null || !ref.isValid()) return;
        Store<EntityStore> store = ref.getStore();
        if (!store.getExternalData().getWorld().isInThread()) return;
        Player playerComponent = store.getComponent(ref, Player.getComponentType());
        if (playerComponent == null) {
            return;
        }
        CustomUIPage active = playerComponent.getPageManager().getCustomPage();
        if (active != this) {
            return;
        }
        updates.rebuilt();
        var commands = new UICommandBuilder();
        var events = new UIEventBuilder();
        startAtTop.clear();
        draw(ref, commands, events, store);
        var wanted = PageTree.of(commands.getCommands(), events.getEvents());
        var part = shownPart();
        // A redraw throws every element away and scroll bars jump to the top, so change the open screen instead.
        // Another tab or page of a list is a new view and starts at the top.
        if (!startAtTop.isEmpty()) wanted.startAtTop(startAtTop);
        var list = shownList();
        if (listArea() != null && !java.util.Objects.equals(list, lastList)) wanted.replace(listArea());
        lastList = list;
        var change = screen != null && java.util.Objects.equals(part, lastPart) ? screen.update(wanted) : null;
        if (change == null) {
            if (screen != null && java.util.Objects.equals(part, lastPart))
                LOGGER.atFine().log("%s was redrawn: %s", getClass().getSimpleName(), screen.reason);
            screen = wanted;
        }
        lastPart = part;
        playerComponent.getPageManager().updateLegacyCustomPage(new CustomPage(getClass().getName(), false, change == null, lifetime,
            change == null ? commands.getCommands() : change.commands(), change == null ? events.getEvents() : change.bindings()));
    }

    /** Fills in the whole page. Called when it opens and again after every change. */
    protected abstract void draw(Ref<EntityStore> ref, UICommandBuilder commands, UIEventBuilder events, Store<EntityStore> store);

    /** Which tab, section or list page is open. Scroll bars stay put while this is equal and start at the top when it changes. */
    protected Object shownPart() { return null; }

    /** The area whose list starts at the top when {@link #shownList()} changes, while a category strip beside it stays put. */
    protected String listArea() { return null; }
    protected Object shownList() { return null; }

    /** True while the page still shows the part and list it was last drawn with. */
    protected final boolean samePart() {
        return java.util.Objects.equals(shownPart(), lastPart) && java.util.Objects.equals(shownList(), lastList);
    }

    /**
     * Call while drawing for an area that shows one thing at a time, such as a notice being read. Its scroll bar starts
     * at the top when that thing changes, while the rest of the page stays put.
     */
    protected final void contents(String selector, Object shown) {
        if (lastContents.containsKey(selector) && !java.util.Objects.equals(lastContents.get(selector), shown)) startAtTop.add(selector);
        lastContents.put(selector, shown);
    }

    @Override
    public final void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder commands, @Nonnull UIEventBuilder events, @Nonnull Store<EntityStore> store) {
        draw(ref, commands, events, store);
        screen = PageTree.of(commands.getCommands(), events.getEvents());
        lastPart = shownPart();
        lastList = shownList();
    }

    @Override
    protected void sendUpdate(@Nullable UICommandBuilder commandBuilder, @Nullable UIEventBuilder eventBuilder, boolean clear) {
        if (dismissed) {
            return;
        }
        Ref<EntityStore> ref = this.playerRef.getReference();
        if (ref == null || !ref.isValid()) return;
        World world = ref.getStore().getExternalData().getWorld();
        updates.enqueue(world, () -> !dismissed && ref == playerRef.getReference() && ref.isValid(),
            () -> sendTo(ref,commandBuilder,eventBuilder,clear));
    }

    /** Send in order with page rebuilds when the caller already runs on the owning world. */
    protected final void sendWorldUpdate(@Nullable UICommandBuilder commandBuilder, @Nullable UIEventBuilder eventBuilder, boolean clear) {
        var ref = playerRef.getReference();
        if (ref == null || !ref.isValid() || !ref.getStore().getExternalData().getWorld().isInThread()) return;
        sendTo(ref,commandBuilder,eventBuilder,clear);
    }

    private void sendTo(Ref<EntityStore> ref, UICommandBuilder commandBuilder, UIEventBuilder eventBuilder, boolean clear) {
        var store = ref.getStore();
        store.assertThread();
        if (dismissed || !ref.isValid()) {
            return;
        }
        Player playerComponent = store.getComponent(ref, Player.getComponentType());
        if (playerComponent == null) {
            return;
        }
        if (playerComponent.getPageManager().getCustomPage() != this) {
            return;
        }
        var commands = commandBuilder != null ? commandBuilder.getCommands() : UICommandBuilder.EMPTY_COMMAND_ARRAY;
        var bindings = eventBuilder != null ? eventBuilder.getEvents() : UIEventBuilder.EMPTY_EVENT_BINDING_ARRAY;
        if (clear) screen = PageTree.of(commands, bindings);
        else if (screen != null) screen.apply(commands, bindings);
        playerComponent.getPageManager()
            .updateLegacyCustomPage(new CustomPage(this.getClass().getName(), false, clear, this.lifetime, commands, bindings));
    }
}
