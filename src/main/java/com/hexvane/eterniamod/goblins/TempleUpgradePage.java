package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.builtin.augmentblocks.AugmentBlock;
import com.hypixel.hytale.builtin.augmentblocks.AugmentBlocksUtils;
import com.hypixel.hytale.builtin.augmentblocks.AugmentUpgrades;
import com.hypixel.hytale.builtin.augmentblocks.config.TriggerVolumeSignal;
import com.hypixel.hytale.builtin.augmentblocks.ui.AugmentUpgradePage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.codecs.EnumCodec;
import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.player.pages.CustomUIPage;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.MaterialQuantity;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.OpenCustomUIInteraction;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * Vanilla's augment repair page, registered under its own id so every augment block uses it. It differs in one way:
 * the repair runs through {@link TempleUpgrades}, so a step made in a temple copy goes to the party's own ledgers
 * instead of the server's flags, and the signal check reads the same place.
 */
public class TempleUpgradePage extends InteractiveCustomUIPage<TempleUpgradePage.PageData> {

    private static final String PAGE_UI = "Pages/AugmentUpgradePage.ui";
    private static final Value<String> SATISFIED_QUANTITY_COLOR = Value.ref(PAGE_UI, "SatisfiedQuantityColor");
    private static final Value<String> UNSATISFIED_QUANTITY_COLOR = Value.ref(PAGE_UI, "UnsatisfiedQuantityColor");

    @Nonnull
    private final Ref<ChunkStore> blockRef;
    @Nonnull
    private final AugmentBlock block;
    @Nonnull
    private final Supplier config;

    /**
     * One-shot status line shown on the next build (e.g. after a failed or successful upgrade), then cleared.
     */
    @Nullable
    private Message pendingStatus;

    private TempleUpgradePage(@Nonnull PlayerRef playerRef, @Nonnull Ref<ChunkStore> blockRef, @Nonnull AugmentBlock block, @Nonnull Supplier config) {
        super(playerRef, CustomPageLifetime.CanDismissOrCloseThroughInteraction, PageData.CODEC);
        this.blockRef = blockRef;
        this.block = block;
        this.config = config;
    }

    @Override
    public void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder commandBuilder, @Nonnull UIEventBuilder eventBuilder, @Nonnull Store<EntityStore> store) {
        commandBuilder.append(PAGE_UI);

        final var next = block.getLevel(block.getCurrentLevel() + 1);
        final boolean repaired = next == null;
        commandBuilder.set("#State.Text", Message.translation(repaired
            ? "server.customUI.augmentable.repaired"
            : "server.customUI.augmentable.broken"));

        final var blockType = AugmentBlocksUtils.currentBlockType(blockRef.getStore(), blockRef);
        final var item = blockType != null ? blockType.getItem() : null;
        if (item != null) {
            commandBuilder.set("#Title.Text", item.getTranslationMessage());
            commandBuilder.set("#Description.TextSpans", item.getDescriptionTranslationMessage());
        } else {
            commandBuilder.set("#Title.Text", Message.translation("server.customUI.augmentable.title"));
            commandBuilder.set("#Description.Visible", false);
        }

        final boolean requirementsMet = !repaired && AugmentUpgrades.requirementsMet(blockRef, block, next);
        commandBuilder.clear("#CostList");
        if (repaired) {
            commandBuilder.set("#CostRow.Visible", false);
            if (item != null) {
                // A message nested as a parameter only renders through TextSpans.
                commandBuilder.set("#RepairedMessage.TextSpans", Message.translation("server.customUI.augmentable.repairedMessage")
                    .param("device", item.getTranslationMessage()));
                commandBuilder.set("#RepairedMessage.Visible", true);
            }
            commandBuilder.set("#UpgradeButton.Text", Message.translation("server.customUI.augmentable.close"));
            eventBuilder.addEventBinding(CustomUIEventBindingType.Activating, "#UpgradeButton",
                new EventData().append("Action", Action.Close.name()));
        } else {
            final var inventory = InventoryComponent.getCombined(store, ref, InventoryComponent.HOTBAR_FIRST);
            final var cost = next.getCost();
            for (int i = 0; i < cost.length; i++) {
                commandBuilder.append("#CostList", "Pages/AugmentCostSlot.ui");
                buildCostSlot(commandBuilder, "#CostList[" + i + "]", inventory, cost[i]);
            }
            final boolean canPay = inventory.canRemoveMaterials(List.of(cost), true, true);
            final boolean canRepair = requirementsMet && canPay;
            commandBuilder.set("#UpgradeButton.Disabled", !canRepair);
            eventBuilder.addEventBinding(CustomUIEventBindingType.Activating, "#UpgradeButton",
                new EventData().append("Action", Action.Upgrade.name()));
        }

        var status = pendingStatus;
        pendingStatus = null;
        if (status == null && !repaired && !requirementsMet) {
            status = Message.translation("server.customUI.augmentable.requiresOnline");
        }
        commandBuilder.set("#PendingStatus.Visible", status != null);
        if (status != null) {
            commandBuilder.set("#PendingStatus.Text", status);
        }
    }

    /**
     * Fills one appended {@code Pages/AugmentCostSlot.ui} with the material's icon and its have/need count.
     */
    private static void buildCostSlot(
        @Nonnull UICommandBuilder commandBuilder,
        @Nonnull String selector,
        @Nonnull ItemContainer inventory,
        @Nonnull MaterialQuantity cost
    ) {
        if (cost.getItemId() != null) {
            commandBuilder.set(selector + " #Item.ItemId", cost.getItemId());
        }
        final int have = inventory.countRemovableMaterial(cost, true);
        final int need = cost.getQuantity();
        final boolean satisfied = have >= need;
        commandBuilder.set(selector + " #Quantity.Text", Message.translation("server.customUI.augmentable.costCount")
            .param("have", have)
            .param("need", need));
        commandBuilder.set(selector + " #Quantity.Style.TextColor", satisfied ? SATISFIED_QUANTITY_COLOR : UNSATISFIED_QUANTITY_COLOR);
        commandBuilder.set(selector + " #SlotValid.Visible", satisfied);
        commandBuilder.set(selector + " #SlotInvalid.Visible", !satisfied);
    }

    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PageData data) {
        if (data.action == Action.Close) {
            close();
            return;
        }
        if (data.action != Action.Upgrade) return;

        final var validationSignal = config.getTriggerVolumeUpgradeSignal(store.getExternalData().getWorld());
        final var blockPos = validationSignal != null ? AugmentBlocksUtils.worldPos(blockRef.getStore(), blockRef) : null;
        final var result = TempleUpgrades.tryUpgrade(ref, store, blockRef, block);
        if (validationSignal != null && blockPos != null && (result == AugmentUpgrades.Result.Upgraded || result == AugmentUpgrades.Result.Replaced)) {
            validationSignal.send(store, ref, new Vector3d(blockPos).add(0.5, 0.5, 0.5));
        }

        if (result == AugmentUpgrades.Result.Replaced || result == AugmentUpgrades.Result.Invalid) {
            close();
            return;
        }

        // A success already shows as the REPAIRED state line, so only failures get a message.
        pendingStatus = result == AugmentUpgrades.Result.Upgraded ? null : AugmentUpgradePage.statusOf(result, block.getCurrentLevel());
        rebuild();
    }

    public static class Supplier implements OpenCustomUIInteraction.CustomPageSupplier {

        public static final BuilderCodec<Supplier> CODEC = BuilderCodec.builder(Supplier.class, Supplier::new)
            .append(
                new KeyedCodec<>("GameFlagIdForUpgradeSignal", Codec.STRING),
                (o, v) -> o.gameFlagIdForUpgradeSignal = v,
                o -> o.gameFlagIdForUpgradeSignal
            )
            .documentation("Game flag to check before an upgrade. If it is not set, every successful upgrade sends the ValidationSignalToEmit.")
            .add()
            .append(
                new KeyedCodec<>("GameFlagLevelForUpgradeSignal", Codec.INTEGER),
                (o, v) -> o.gameFlagLevelForUpgradeSignal = v,
                o -> Integer.valueOf(o.gameFlagLevelForUpgradeSignal)
            )
            .documentation("Exact level that the GameFlagValidationId flag must have before the upgrade. Defaults to 0.")
            .add()
            .append(
                new KeyedCodec<>("TriggerVolumeUpgradeSignal", TriggerVolumeSignal.CODEC),
                (o, v) -> o.triggerVolumeUpgradeSignal = v,
                o -> o.triggerVolumeUpgradeSignal
            )
            .documentation("Signal to send to the trigger volumes with a radius of the augment block after a successful upgrade (if the game flag condition is met).")
            .add()
            .build();

        @Nullable
        private String gameFlagIdForUpgradeSignal;
        private int gameFlagLevelForUpgradeSignal;
        @Nullable
        private TriggerVolumeSignal triggerVolumeUpgradeSignal;

        @Nullable
        @Override
        public CustomUIPage tryCreate(@Nonnull Ref<EntityStore> ref, @Nonnull ComponentAccessor<EntityStore> componentAccessor,
                                      @Nonnull PlayerRef playerRef, @Nonnull InteractionContext context) {
            final var targetBlock = context.getTargetBlock();
            if (targetBlock == null) return null;

            final var world = componentAccessor.getExternalData().getWorld();
            final var blockRef = BlockModule.getBlockEntity(world, targetBlock.x, targetBlock.y, targetBlock.z);
            if (blockRef == null) return null;

            final var block = blockRef.getStore().getComponent(blockRef, AugmentBlock.getComponentType());
            return block != null ? new TempleUpgradePage(playerRef, blockRef, block, this) : null;
        }

        @Nullable
        private TriggerVolumeSignal getTriggerVolumeUpgradeSignal(@Nonnull com.hypixel.hytale.server.core.universe.world.World world) {
            if (triggerVolumeUpgradeSignal == null) return null;
            if (gameFlagIdForUpgradeSignal != null && GoblinCampaign.level(world, gameFlagIdForUpgradeSignal) != gameFlagLevelForUpgradeSignal) {
                return null;
            }
            return triggerVolumeUpgradeSignal;
        }
    }

    public static class PageData {
        public static final BuilderCodec<PageData> CODEC = BuilderCodec.builder(PageData.class, PageData::new)
            .append(
                new KeyedCodec<>("Action", new EnumCodec<>(Action.class)),
                (o, v) -> o.action = v,
                o -> o.action
            )
            .add()
            .build();

        public Action action;
    }

    public enum Action {
        Upgrade,
        Close
    }
}
