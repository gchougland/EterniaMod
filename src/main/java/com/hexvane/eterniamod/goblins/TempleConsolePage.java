package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.builtin.augmentblocks.AugmentBlock;
import com.hypixel.hytale.builtin.augmentblocks.AugmentUpgrades;
import com.hypixel.hytale.builtin.augmentblocks.config.AugmentBlockUpgradeLevel;
import com.hypixel.hytale.builtin.augmentblocks.ui.AugmentUpgradePage;
import com.hypixel.hytale.builtin.portals.integrations.PortalUpgradesConfig;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.codecs.EnumCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.MaterialQuantity;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Vanilla's goblin lab console page, registered under its own id. The upgrade runs through {@link TempleUpgrades},
 * so a console step made in a temple copy goes to the party's own ledgers instead of the server's flags.
 */
public class TempleConsolePage extends InteractiveCustomUIPage<TempleConsolePage.PageData> {

    private static final String CONSOLE_UI = "Pages/GoblinLabConsolePage.ui";
    private static final Value<String> FILLED_QUANTITY_COLOR = Value.ref(CONSOLE_UI, "FilledQuantityColor");
    private static final Value<String> DEFAULT_QUANTITY_COLOR = Value.ref(CONSOLE_UI, "DefaultQuantityColor");
    private static final Value<String> COMPLETED_LEVEL_COLOR = Value.ref(CONSOLE_UI, "CompletedLevelColor");
    private static final Value<String> ACTIVE_LEVEL_COLOR = Value.ref(CONSOLE_UI, "ActiveLevelColor");
    private static final Value<String> LOCKED_LEVEL_COLOR = Value.ref(CONSOLE_UI, "LockedLevelColor");

    @Nonnull
    private final Ref<ChunkStore> blockRef;
    @Nonnull
    private final AugmentBlock block;
    @Nonnull
    private final OpeningTimes openingTimes;

    /** One-shot status line shown on the next build (e.g. after a failed or successful upgrade), then cleared. */
    @Nullable
    private Message pendingStatus;

    private TempleConsolePage(@Nonnull PlayerRef playerRef, @Nonnull Ref<ChunkStore> blockRef, @Nonnull AugmentBlock block) {
        super(playerRef, CustomPageLifetime.CanDismissOrCloseThroughInteraction, PageData.CODEC);
        this.blockRef = blockRef;
        this.block = block;
        this.openingTimes = OpeningTimes.resolve();
    }

    @Nullable
    public static TempleConsolePage tryCreate(@Nonnull PlayerRef playerRef, @Nonnull Ref<ChunkStore> blockRef) {
        final var block = blockRef.getStore().getComponent(blockRef, AugmentBlock.getComponentType());
        return block != null ? new TempleConsolePage(playerRef, blockRef, block) : null;
    }

    @Override
    public void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder commandBuilder, @Nonnull UIEventBuilder eventBuilder, @Nonnull Store<EntityStore> store) {
        commandBuilder.append(CONSOLE_UI);

        final int level = block.getCurrentLevel();
        commandBuilder.set("#Status.Text", Message.translation("server.customUI.goblinConsole.currentOpening")
            .param("minutes", openingTimes.openingMinutes(level)));

        final var inventory = InventoryComponent.getCombined(store, ref, InventoryComponent.HOTBAR_FIRST);
        final var next = block.getLevel(level + 1);
        final boolean canPay = next != null && inventory.canRemoveMaterials(List.of(next.getCost()), true, true);

        commandBuilder.clear("#LevelList");
        final int slots = block.getMaxLevel();
        for (int i = 0; i < slots; i++) {
            commandBuilder.append("#LevelList", "Pages/GoblinLabLevelStep.ui");
            buildLevelStep(commandBuilder, "#LevelList[" + i + "]", i + 1, level, canPay, slots);
        }

        commandBuilder.clear("#CostList");
        if (next != null) {
            final var cost = next.getCost();
            for (int i = 0; i < cost.length; i++) {
                commandBuilder.append("#CostList", "Pages/AugmentCostSlot.ui");
                buildCostSlot(commandBuilder, "#CostList[" + i + "]", inventory, cost[i]);
            }
        }

        buildUpgradeButton(commandBuilder, eventBuilder, next, canPay, level);

        if (pendingStatus != null) {
            commandBuilder.set("#PendingStatus.Text", pendingStatus);
            commandBuilder.set("#PendingStatus.Visible", true);
            pendingStatus = null;
        } else {
            commandBuilder.set("#PendingStatus.Visible", false);
        }
    }

    private void buildLevelStep(
        @Nonnull UICommandBuilder commandBuilder,
        @Nonnull String selector,
        int slotLevel,
        int currentLevel,
        boolean canPay,
        int slots
    ) {
        final boolean completed = currentLevel >= slotLevel;
        final boolean current = currentLevel + 1 == slotLevel;
        final boolean locked = !completed && !current;
        commandBuilder.set(selector + " #LevelLabel.Text", Message.translation("server.customUI.goblinConsole.level")
            .param("level", slotLevel));
        final Value<String> levelColor;
        if (completed) {
            levelColor = COMPLETED_LEVEL_COLOR;
        } else if (locked) {
            levelColor = LOCKED_LEVEL_COLOR;
        } else {
            levelColor = ACTIVE_LEVEL_COLOR;
        }
        commandBuilder.set(selector + " #LevelLabel.Style.TextColor", levelColor);
        commandBuilder.set(selector + " #CurrentGlow.Visible", current);
        commandBuilder.set(selector + " #CheckChecked.Visible", completed);
        commandBuilder.set(selector + " #CheckReady.Visible", current && canPay);
        commandBuilder.set(selector + " #CheckEmpty.Visible", current && !canPay);
        commandBuilder.set(selector + " #CheckLocked.Visible", locked);
        commandBuilder.set(selector + " #Arrow.Visible", slotLevel < slots);
    }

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
        final boolean filled = have >= need;
        commandBuilder.set(selector + " #Quantity.Text", Message.translation("server.customUI.goblinConsole.costCount")
            .param("have", have)
            .param("need", need));
        commandBuilder.set(selector + " #Quantity.Style.TextColor", filled ? FILLED_QUANTITY_COLOR : DEFAULT_QUANTITY_COLOR);
        commandBuilder.set(selector + " #SlotValid.Visible", filled);
        commandBuilder.set(selector + " #SlotInvalid.Visible", !filled);
    }

    private void buildUpgradeButton(
        @Nonnull UICommandBuilder commandBuilder,
        @Nonnull UIEventBuilder eventBuilder,
        @Nullable AugmentBlockUpgradeLevel next,
        boolean canPay,
        int level
    ) {
        if (next == null) {
            commandBuilder.set("#UpgradeButton.Text", Message.translation("server.customUI.goblinConsole.upgradeMax"));
            commandBuilder.set("#UpgradeButton.Disabled", true);
            return;
        }

        commandBuilder.set("#UpgradeButton.Text", Message.translation("server.customUI.goblinConsole.upgrade")
            .param("minutes", openingTimes.extraMinutes(level + 1)));
        final boolean canUpgrade = AugmentUpgrades.requirementsMet(blockRef, block, next) && canPay;
        commandBuilder.set("#UpgradeButton.Disabled", !canUpgrade);
        eventBuilder.addEventBinding(CustomUIEventBindingType.Activating, "#UpgradeButton",
            new EventData().append("Action", Action.Upgrade.name()));
    }

    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PageData data) {
        if (data.action == Action.Upgrade) {
            final var result = TempleUpgrades.tryUpgrade(ref, store, blockRef, block);
            if (result == AugmentUpgrades.Result.Replaced || result == AugmentUpgrades.Result.Invalid) {
                close();
                return;
            }
            pendingStatus = AugmentUpgradePage.statusOf(result, block.getCurrentLevel());
            rebuild();
            return;
        }
    }
    
    private record OpeningTimes(int baseSeconds, @Nullable PortalUpgradesConfig upgrades) {

        @Nonnull
        static OpeningTimes resolve() {
            for (final var item : Item.getAssetMap().getAssetMap().values()) {
                final var portalKey = item.getPortalKey();
                if (portalKey == null) continue;
                final var portalType = portalKey.getPortalType();
                if (portalType == null) continue;
                final var gameplayConfig = portalType.getGameplayConfig();
                if (gameplayConfig == null) continue;
                final var upgrades = gameplayConfig.getPluginConfig().get(PortalUpgradesConfig.class);
                if (upgrades == null) continue;
                return new OpeningTimes(portalKey.getTimeLimitSeconds(), upgrades);
            }
            return new OpeningTimes(0, null);
        }

        int openingMinutes(int level) {
            return toMinutes(baseSeconds + extraOpeningSeconds(level));
        }

        int extraMinutes(int level) {
            return toMinutes(extraOpeningSeconds(level) - extraOpeningSeconds(level - 1));
        }

        private int extraOpeningSeconds(int level) {
            if (level < 1 || upgrades == null) return 0;
            final var upgrade = upgrades.getUpgrade(level);
            return upgrade == null ? 0 : upgrade.getExtraTimeLimitSeconds();
        }

        private static int toMinutes(int seconds) {
            return (int) TimeUnit.SECONDS.toMinutes(seconds);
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
            .append(
                new KeyedCodec<>("Option", Codec.STRING),
                (o, v) -> o.option = v,
                o -> o.option
            )
            .add()
            .build();

        public Action action;
        public String option;
    }

    public enum Action {
        Select,
        Upgrade
    }
}
