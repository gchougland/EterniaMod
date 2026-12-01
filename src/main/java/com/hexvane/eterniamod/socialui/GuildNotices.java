package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.GuildService;
import com.hexvane.eterniamod.chat.ChatDock;
import com.hexvane.eterniamod.chat.ChatLine;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/** Called on the social worker. Deliver only after the authoritative transaction commits. */
public final class GuildNotices {
    private GuildNotices() {}

    static String invite(EterniaServices services, UUID actor, UUID target) {
        return invite(services, actor, target, GuildNotices::deliver);
    }

    static String invite(EterniaServices services, UUID actor, UUID target, BiConsumer<UUID, ChatLine.Invite> tell) {
        var sent = services.batch(() -> {
            var guilds = services.guilds();
            var invite = guilds.issueInvite(actor, target);
            var guild = guilds.find(invite.guild()).orElseThrow();
            String name = services.accounts().find(actor).orElseThrow().displayName();
            return new ChatLine.GuildInvite(invite.id(), name, guild.name(), invite.expires().toEpochMilli());
        });
        tell.accept(target, sent);
        return sent.id();
    }

    static void requestJoin(EterniaServices services, UUID actor, UUID guildId, BiConsumer<UUID, ChatLine.Invite> tell) {
        record Request(List<UUID> reviewers, ChatLine.GuildRequest line) {}
        var request = services.batch(() -> {
            var guilds = services.guilds();
            var submitted = guilds.submitRequest(actor, guildId);
            if (submitted.isEmpty()) return null;
            var guild = guilds.find(guildId).orElseThrow();
            var roles = guilds.roles(guild.leader()).stream()
                .filter(role -> role.capabilities().contains("member.invite"))
                .map(GuildService.Role::id).collect(Collectors.toSet());
            var reviewers = guilds.members(guildId).stream().filter(member -> roles.contains(member.role()))
                .map(GuildService.Membership::playerId).toList();
            String name = services.accounts().find(actor).orElseThrow().displayName();
            return new Request(reviewers, new ChatLine.GuildRequest(guildId, actor, submitted.get().revision(), name, guild.name()));
        });
        if (request != null) request.reviewers().forEach(id -> tell.accept(id, request.line()));
    }

    static void confirmJoin(EterniaServices services, UUID player) {
        var universe = com.hypixel.hytale.server.core.universe.Universe.get();
        var online = universe == null ? null : universe.getPlayer(player);
        if (online != null) services.guilds().takeJoinNotice(player).ifPresent(name ->
            online.sendMessage(com.hypixel.hytale.server.core.Message.raw("You joined " + name + "!")));
    }

    static void deliver(UUID player, ChatLine.Invite invitation) {
        var universe = Universe.get();
        var online = universe == null ? null : universe.getPlayer(player);
        if (online != null) ChatDock.deliver(online, ChatLine.invite(invitation));
    }

    public record Answer(boolean finished, String message) {}

    public static CompletableFuture<Answer> accept(UUID actor, ChatLine.Invite invitation) {
        var plugin = EterniaModPlugin.get();
        if (plugin == null) return CompletableFuture.completedFuture(new Answer(false, "Guilds are unavailable right now."));
        var services = plugin.getServices();
        return SocialUiBootstrap.supply(services, () -> {
            try {
                if (invitation instanceof ChatLine.GuildInvite invite) {
                    services.guilds().acceptInvite(actor, invite.id());
                    confirmJoin(services, actor);
                    return new Answer(true, "");
                }
                var request = (ChatLine.GuildRequest) invitation;
                boolean joined = services.guilds().answerRequest(actor, request.applicant(), true, request.guild(), request.revision());
                if (joined) confirmJoin(services, request.applicant());
                return new Answer(true, joined ? request.inviter() + " joined your guild." : "They already joined another guild.");
            } catch (DomainException failure) {
                if (failure.code() == DomainException.Code.STORAGE_UNAVAILABLE) throw failure;
                return new Answer(true, failure.getMessage());
            }
        });
    }

    static List<ChatLine.Invite> pending(EterniaServices services, UUID player) {
        return services.batch(() -> {
            var guilds = services.guilds();
            var member = guilds.membership(player);
            if (member.isEmpty()) {
                var invites = guilds.invitations(player);
                var profiles = guilds.profiles(invites.stream().map(GuildService.Invitation::guild).toList());
                return invites.stream().filter(i -> profiles.containsKey(i.guild())).<ChatLine.Invite>map(i ->
                    new ChatLine.GuildInvite(i.id(), "A guild member", profiles.get(i.guild()).name(), i.expires().toEpochMilli())).toList();
            }
            var requests = guilds.requests(player);
            if (requests.isEmpty()) return List.of();
            var names = services.accounts().findAll(requests.stream().map(GuildService.JoinRequest::player).toList());
            String guildName = guilds.find(member.get().guildId()).orElseThrow().name();
            return requests.stream().filter(r -> names.containsKey(r.player())).<ChatLine.Invite>map(r ->
                new ChatLine.GuildRequest(r.guild(), r.player(), r.revision(), names.get(r.player()).displayName(), guildName)).toList();
        });
    }
}
