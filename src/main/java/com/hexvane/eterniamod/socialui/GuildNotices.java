package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.GuildService;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/** Called on the social worker. Deliver only after the authoritative transaction commits. */
final class GuildNotices {
    private GuildNotices() {}

    static String invite(EterniaServices services, UUID actor, UUID target) {
        return invite(services, actor, target, FriendNotices::tell);
    }

    static String invite(EterniaServices services, UUID actor, UUID target, BiConsumer<UUID, String> tell) {
        record Sent(String id, String text) {}
        var sent = services.batch(() -> {
            var guilds = services.guilds();
            String id = guilds.invite(actor, target);
            var guild = guilds.find(guilds.membership(actor).orElseThrow().guildId()).orElseThrow();
            String name = services.accounts().find(actor).orElseThrow().displayName();
            return new Sent(id, name + " invited you to join " + guild.name() + ". Open Guild in your Journal to accept.");
        });
        tell.accept(target, sent.text());
        return sent.id();
    }

    static void requestJoin(EterniaServices services, UUID actor, UUID guildId, BiConsumer<UUID, String> tell) {
        record Request(List<UUID> reviewers, String text) {}
        var request = services.batch(() -> {
            var guilds = services.guilds();
            if (!guilds.requestJoin(actor, guildId)) return null;
            var guild = guilds.find(guildId).orElseThrow();
            var roles = guilds.roles(guild.leader()).stream()
                .filter(role -> role.capabilities().contains("member.invite"))
                .map(GuildService.Role::id).collect(Collectors.toSet());
            var reviewers = guilds.members(guildId).stream().filter(member -> roles.contains(member.role()))
                .map(GuildService.Membership::playerId).toList();
            String name = services.accounts().find(actor).orElseThrow().displayName();
            return new Request(reviewers, name + " asked to join " + guild.name()
                + ". Open Guild in your Journal and choose Members, then Requests.");
        });
        if (request != null) request.reviewers().forEach(id -> tell.accept(id, request.text()));
    }

    static void confirmJoin(EterniaServices services, UUID player) {
        var universe = com.hypixel.hytale.server.core.universe.Universe.get();
        var online = universe == null ? null : universe.getPlayer(player);
        if (online != null) services.guilds().takeJoinNotice(player).ifPresent(name ->
            online.sendMessage(com.hypixel.hytale.server.core.Message.raw("You joined " + name + "!")));
    }

    static String pending(EterniaServices services, UUID player) {
        return services.batch(() -> {
            var guilds = services.guilds();
            if (guilds.membership(player).isEmpty()) {
                return guilds.invitations(player).isEmpty() ? "" : "You have a guild invitation. Open Guild in your Journal to accept.";
            }
            return guilds.requests(player).isEmpty() ? "" : "Players are waiting to join your guild. Open Guild in your Journal and choose Members, then Requests.";
        });
    }
}
