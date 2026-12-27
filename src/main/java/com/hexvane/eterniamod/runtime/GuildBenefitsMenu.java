package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.GuildBenefitService;
import com.hexvane.eterniamod.domain.GuildService;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The confirmed guild and purchase source are captured on the server, then rechecked at redemption. Storage runs on the menu workers. */
public final class GuildBenefitsMenu {
    private record Snapshot(GuildService.Guild guild, List<GuildBenefitService.Voucher> vouchers) {}

    private GuildBenefitsMenu() {}

    public static void open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        var services = plugin.getServices();
        UUID actor = player.getUuid();
        ChoicePage.openLoading(ref, store, player, "Guild vouchers", "Use a purchased guild upgrade for your guild. Only the guild leader can use them.",
            () -> SocialUiBootstrap.supply(services, () -> services.batch(() -> {
                var member = services.guilds().membership(actor).orElse(null);
                var guild = member == null ? null : services.guilds().find(member.guildId()).orElse(null);
                boolean permitted = guild != null && services.guilds().can(actor, guild.id(), "commerce.purchase_for_guild");
                return new Snapshot(guild, permitted ? services.guildBenefits().available(actor) : List.of());
            })), loaded -> choices(plugin, player, loaded));
    }

    private static List<ChoicePage.Choice> choices(EterniaModPlugin plugin, PlayerRef player, Snapshot loaded) {
        var choices = new ArrayList<ChoicePage.Choice>();
        for (var voucher : loaded.vouchers()) {
            String name = voucher.benefit().name(), guild = loaded.guild().name();
            UUID receipt = UUID.randomUUID();
            choices.add(new ChoicePage.Choice(name + " · " + voucher.available() + " available", "Review", (r, s) ->
                ChoicePage.open(r, s, player, "Upgrade " + guild, "Use one purchased charter to give " + guild + " the " + name + ".", List.of(
                    new ChoicePage.Choice("Give this to " + guild, "Confirm", (rr, ss) -> redeem(plugin, rr, ss, player, loaded.guild(), voucher, receipt)),
                    new ChoicePage.Choice("Keep this voucher", "Back", (rr, ss) -> open(plugin, rr, ss, player))))));
        }
        return choices;
    }

    private static void redeem(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player,
            GuildService.Guild guild, GuildBenefitService.Voucher voucher, UUID receipt) {
        var services = plugin.getServices();
        UUID actor = player.getUuid();
        SocialUiBootstrap.supply(services, () -> services.guildBenefits().redeem(actor, guild.id(), voucher.grantId(), "guild-ui:" + receipt))
            .whenCompleteAsync((done, failure) -> {
                if (failure != null) {
                    Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
                    player.sendMessage(Message.raw(cause instanceof DomainException && cause.getMessage() != null ? cause.getMessage() : "That voucher could not be used. Try again."));
                } else {
                    player.sendMessage(Message.raw(done.active() ? voucher.benefit().name() + " is available to " + guild.name() + "."
                        : "This gift is no longer active because its purchase was reversed."));
                    if (done.active() && done.benefitId().equals(GuildBenefitService.WAYGATE)) player.sendMessage(Message.raw(
                        "Your guild portal is with your guild decorations. Stand on your guild plot, open Home, choose Guild plots and press Browse."));
                }
                if (ref.isValid()) open(plugin, ref, store, player);
            }, store.getExternalData().getWorld());
    }
}
