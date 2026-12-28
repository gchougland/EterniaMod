package com.hexvane.eterniamod.merchants;

import com.hexvane.eterniamod.inventory.WorldInventories;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterItemStack;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterPage.BarterEventData;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterShopAsset;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterShopState;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterTrade;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.ItemUtils;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.modules.item.ItemModule;
import com.hypixel.hytale.server.core.modules.time.WorldTimeResource;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The game's merchant screen, with stock that belongs to the player looking at it. */
final class MerchantPage extends InteractiveCustomUIPage<BarterEventData> {
    private static final String TEXT = "server.barter.customUI.barterPage.";
    private static final int CARDS_PER_ROW = 3;

    private final BarterShopAsset shop;
    private final String merchant;
    /** The restock on screen: a press on an older one refreshes the page instead of buying something else. */
    private String shown = "";

    MerchantPage(PlayerRef player, String shopId) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, BarterEventData.CODEC);
        shop = BarterShopAsset.getAssetMap().getAsset(shopId);
        merchant = MerchantPurchases.key(WorldInventories.currentGroup(player.getUuid()), shopId);
    }

    @Override public void build(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder events, Store<EntityStore> store) {
        if (shop == null) return;
        var time = BarterShopState.getShopGameTime(store);
        var offer = MerchantOffer.of(shop, time);
        shown = offer.id();
        c.append("Pages/BarterPage.ui");
        c.set("#ShopTitle.Text", Message.translation(shop.getDisplayNameKey() != null ? shop.getDisplayNameKey() : shop.getId()));
        var restock = restockText(offer.restock(), time);
        if (restock != null) c.set("#RefreshTimer.Text", restock);
        c.clear("#TradeGrid");
        for (int i = 0; i < offer.trades().length; i++) {
            var trade = offer.trades()[i];
            String at = "#TradeGrid[" + i + "]";
            c.append("#TradeGrid", "Pages/BarterTradeRow.ui");
            c.set(at + " #OutputSlot.ItemId", shownItem(trade.getOutput().getItemId()));
            c.set(at + " #OutputQuantity.Text", count(trade.getOutput().getQuantity()));
            if (trade.getInput().length > 0) {
                String item = trade.getInput()[0].getItemId();
                c.set(at + " #InputSlot.ItemId", shownItem(item));
                c.set(at + " #InputQuantity.Text", count(price(trade.getInput()).get(item)));
            }
            var press = EventData.of("TradeIndex", String.valueOf(i)).append("Quantity", "1");
            events.addEventBinding(CustomUIEventBindingType.Activating, at + " #TradeButton", press, false);
            events.addEventBinding(CustomUIEventBindingType.RightClicking, at + " #TradeButton", press, false);
        }
        // Fill the last row, or the list is measured too short to scroll to its end.
        for (int i = offer.trades().length; i % CARDS_PER_ROW != 0; i++) c.append("#TradeGrid", "Pages/BarterGridSpacer.ui");
        cards(c, ref, store, offer);
    }

    @Override public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, BarterEventData data) {
        if (shop == null) return;
        var offer = MerchantOffer.of(shop, BarterShopState.getShopGameTime(store));
        if (!offer.id().equals(shown)) { rebuild(); return; }
        int index = data.getTradeIndex();
        if (index < 0 || index >= offer.trades().length || data.getQuantity() <= 0) return;
        var trade = offer.trades()[index];
        if (!valid(trade)) return;
        var inventory = InventoryComponent.getCombined(store, ref, InventoryComponent.HOTBAR_FIRST);
        var price = price(trade.getInput());
        int quantity = Math.min(data.getQuantity(), left(ref, store, offer, index));
        while (quantity > 0 && !affords(inventory, price, quantity)) quantity--;
        // The whole price is taken at once, so a partial payment cannot happen.
        if (quantity <= 0 || !inventory.removeItemStacks(payment(price, quantity)).succeeded()) return;

        var purchases = store.getComponent(ref, MerchantPurchases.type);
        var changed = purchases == null ? new MerchantPurchases() : purchases.clone();
        changed.buy(merchant, offer.id(), index, quantity);
        store.putComponent(ref, MerchantPurchases.type, changed);

        var goods = new ItemStack(trade.getOutput().getItemId(), trade.getOutput().getQuantity() * quantity);
        var rest = inventory.addItemStack(goods).getRemainder();
        int fitted = goods.getQuantity() - (rest == null || rest.isEmpty() ? 0 : rest.getQuantity());
        if (fitted > 0) Player.notifyPickupItem(ref, goods.withQuantity(fitted), null, store);
        if (fitted < goods.getQuantity()) ItemUtils.dropItem(ref, rest, store);

        // Only the cards change, so the list stays where the player scrolled to.
        var c = new UICommandBuilder();
        cards(c, ref, store, offer);
        sendUpdate(c, new UIEventBuilder(), false);
    }

    /** Stock and what the player can pay for, on every card. */
    private void cards(UICommandBuilder c, Ref<EntityStore> ref, Store<EntityStore> store, MerchantOffer offer) {
        var inventory = InventoryComponent.getCombined(store, ref, InventoryComponent.HOTBAR_FIRST);
        for (int i = 0; i < offer.trades().length; i++) {
            var trade = offer.trades()[i];
            String at = "#TradeGrid[" + i + "]";
            boolean valid = valid(trade);
            if (trade.getInput().length > 0) {
                boolean affords = valid && affords(inventory, price(trade.getInput()), 1);
                c.set(at + " #InputSlotBorder.Background", affords ? "#2a5a3a" : "#5a2a2a");
                c.set(at + " #HaveNeedLabel.Text", Message.translation(TEXT + "quantityStock").param("count", valid ? carried(inventory, trade.getInput()[0].getItemId()) : 0));
                c.set(at + " #HaveNeedLabel.Style.TextColor", affords ? "#3d913f" : "#962f2f");
            }
            int left = left(ref, store, offer, i);
            boolean open = valid && left > 0;
            c.set(at + " #Stock.Visible", open);
            c.set(at + " #OutOfStockOverlay.Visible", !open);
            c.set(at + " #TradeButton.Disabled", !open);
            if (open) c.set(at + " #Stock.TextSpans", Message.translation(TEXT + "inStock").param("count", left));
            else {
                c.set(at + " #OutOfStockLabel.Text", Message.translation(TEXT + (valid ? "noStock" : "invalidItem")));
                c.set(at + " #OutOfStockLabel.Style.TextColor", valid ? "#cc4444" : "#cc8844");
                c.set(at + " #TradeButton.Style.Disabled.Background", valid ? "#4a2020" : "#4a3020");
            }
        }
    }

    private int left(Ref<EntityStore> ref, Store<EntityStore> store, MerchantOffer offer, int index) {
        int stock = offer.trades()[index].getMaxStock();
        var purchases = store.getComponent(ref, MerchantPurchases.type);
        return purchases == null ? stock : purchases.left(merchant, offer.id(), index, stock);
    }

    private static boolean valid(BarterTrade trade) {
        for (var input : trade.getInput()) if (!ItemModule.exists(input.getItemId())) return false;
        return ItemModule.exists(trade.getOutput().getItemId());
    }

    private static String shownItem(String item) { return ItemModule.exists(item) ? item : BlockType.UNKNOWN_KEY; }

    private static String count(int quantity) { return quantity > 1 ? String.valueOf(quantity) : ""; }

    /** What one trade costs, the same item listed twice added up. */
    static Map<String, Integer> price(BarterItemStack[] inputs) {
        var price = new LinkedHashMap<String, Integer>();
        for (var input : inputs) price.merge(input.getItemId(), input.getQuantity(), Integer::sum);
        return price;
    }

    private static List<ItemStack> payment(Map<String, Integer> price, int quantity) {
        var stacks = new ArrayList<ItemStack>(price.size());
        price.forEach((item, each) -> stacks.add(new ItemStack(item, Math.multiplyExact(each, quantity))));
        return stacks;
    }

    private static boolean affords(ItemContainer inventory, Map<String, Integer> price, int quantity) {
        return inventory.canRemoveItemStacks(payment(price, quantity));
    }

    private static int carried(ItemContainer inventory, String item) {
        return inventory.countItemStacks(new ItemStack(item, 1)::isStackableWith);
    }

    private Message restockText(Instant restock, Instant now) {
        if (shop.getRefreshInterval() == null || restock == null || !restock.isAfter(now)) return null;
        long days = Math.floorDiv(restock.getEpochSecond(), WorldTimeResource.SECONDS_PER_DAY) - Math.floorDiv(now.getEpochSecond(), WorldTimeResource.SECONDS_PER_DAY);
        if (days > 1) return Message.translation(TEXT + "restocksInDays").param("days", (int) days);
        return Message.translation(TEXT + (days == 1 ? "restocksTomorrow" : "restocksToday")).param("restockTime", LocalTime.of(shop.getRestockHour(), 0).toString());
    }
}
