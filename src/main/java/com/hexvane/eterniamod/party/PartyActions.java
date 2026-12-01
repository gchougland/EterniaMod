package com.hexvane.eterniamod.party;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.chat.ChatDock;
import com.hexvane.eterniamod.chat.ChatLine;
import com.hexvane.eterniamod.domain.AccountService;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.PartyService;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Every party change, from the command, the Party screen or the chat invite buttons, goes through here: the store work
 * runs on the party thread, the other players are told in chat, and the party HUD picks up the new roster. Each call
 * completes with the line to show the player who acted (never exceptionally).
 */
public final class PartyActions {
    private PartyActions() {}

    public static CompletableFuture<String> create(PlayerRef actor) {
        return run(actor, (s, me) -> { s.parties().create(me); return "Party created. Use /e party invite <player>."; });
    }

    public static CompletableFuture<String> invite(PlayerRef actor, UUID target) {
        String name = actor.getUsername();
        return run(actor, (s, me) -> {
            s.parties().invite(me, target);
            var party = s.parties().find(me).orElseThrow();
            long expires = System.currentTimeMillis() + PartyService.INVITE_LIFE.toMillis();
            PlayerRef online = online(target);
            if (online != null) ChatDock.deliver(online, ChatLine.invite(new ChatLine.PartyInvite(party.id(), name, expires)));
            return online == null ? "Party invitation sent. " + nameOf(s, target) + " will see it in the Journal when they come online." : "Party invitation sent.";
        });
    }

    /** {@code /e party accept <player>}: joins the party that player is in. */
    public static CompletableFuture<String> acceptFrom(PlayerRef actor, UUID leader) {
        return run(actor, (s, me) -> { boolean already = s.parties().find(me).isPresent(); return joined(s, me, s.parties().accept(me, leader), already); });
    }

    /** The Accept buttons: joins a party by its id. */
    public static CompletableFuture<String> acceptParty(PlayerRef actor, UUID party) {
        return run(actor, (s, me) -> { boolean already = s.parties().find(me).isPresent(); return joined(s, me, s.parties().acceptParty(me, party), already); });
    }

    /** {@code already}: the player was in that party before, so nobody is told again. */
    private static String joined(EterniaServices s, UUID me, PartyService.Party party, boolean already) {
        if (already) return "You are already in that party.";
        tell(others(party.members(), me), nameOf(s, me) + " joined the party.");
        return "You joined the party.";
    }

    public static CompletableFuture<String> decline(PlayerRef actor, UUID party) {
        return run(actor, (s, me) -> {
            if (!s.parties().decline(me, party)) return "That invite has already ended.";
            s.parties().byId(party).ifPresent(p -> tell(List.of(p.leader()), nameOf(s, me) + " declined your party invite."));
            return "Invitation declined.";
        });
    }

    /** {@code /e party decline <player>}. */
    public static CompletableFuture<String> declineFrom(PlayerRef actor, UUID leader) {
        return run(actor, (s, me) -> {
            UUID party = s.parties().declineFrom(me, leader);
            s.parties().byId(party).ifPresent(p -> tell(List.of(p.leader()), nameOf(s, me) + " declined your party invite."));
            return "Invitation declined.";
        });
    }

    public static CompletableFuture<String> leave(PlayerRef actor) {
        return run(actor, (s, me) -> {
            var before = s.parties().find(me);
            s.parties().leave(me);
            before.ifPresent(p -> {
                var rest = others(p.members(), me);
                tell(rest, nameOf(s, me) + " left the party.");
                if (p.leader().equals(me) && !rest.isEmpty()) {
                    var after = s.parties().byId(p.id());
                    after.ifPresent(now -> tell(rest, nameOf(s, now.leader()) + " now leads the party."));
                }
            });
            return "You left the party.";
        });
    }

    public static CompletableFuture<String> kick(PlayerRef actor, UUID target) {
        return run(actor, (s, me) -> {
            var after = s.parties().kick(me, target);
            String who = nameOf(s, target);
            tell(List.of(target), "You were removed from the party.");
            tell(others(after.members(), me), who + " was removed from the party.");
            return who + " was removed from the party.";
        });
    }

    public static CompletableFuture<String> promote(PlayerRef actor, UUID target) {
        return run(actor, (s, me) -> {
            var after = s.parties().promote(me, target);
            String who = nameOf(s, target);
            tell(List.of(target), "You now lead the party.");
            var rest = others(after.members(), me);
            rest.remove(target);
            tell(rest, who + " now leads the party.");
            return who + " now leads the party.";
        });
    }

    public static CompletableFuture<String> disband(PlayerRef actor) {
        return run(actor, (s, me) -> {
            var old = s.parties().disband(me);
            tell(others(old.members(), me), "The party was disbanded.");
            return "You disbanded the party.";
        });
    }

    // ---------------------------------------------------------------------------------------------------------------

    private interface Work { String apply(EterniaServices services, UUID actor); }

    private static CompletableFuture<String> run(PlayerRef actor, Work work) {
        var plugin = EterniaModPlugin.get();
        var runtime = PartyRuntime.get();
        if (plugin == null || plugin.getServices() == null) return CompletableFuture.completedFuture("Parties are not available right now.");
        var services = plugin.getServices();
        UUID me = actor.getUuid();
        java.util.function.Supplier<String> task = () -> {
            try { return work.apply(services, me); }
            catch (DomainException | IllegalArgumentException | IllegalStateException failure) { return failure.getMessage() == null ? "Party action could not finish." : failure.getMessage(); }
            catch (RuntimeException failure) { return "Party action could not finish."; }
            finally { if (runtime != null) runtime.reload(); }
        };
        return runtime == null ? CompletableFuture.supplyAsync(task) : runtime.supply(task);
    }

    private static List<UUID> others(Collection<UUID> members, UUID me) {
        var list = new ArrayList<>(members);
        list.remove(me);
        return list;
    }

    static String nameOf(EterniaServices services, UUID id) {
        return Optional.ofNullable(services.accounts().findAll(List.of(id)).get(id)).map(AccountService.Account::displayName).orElse("A player");
    }

    private static PlayerRef online(UUID id) {
        var universe = Universe.get();
        return universe == null ? null : universe.getPlayer(id);
    }

    /** A short line in chat to each of {@code players} who is online. */
    static void tell(Collection<UUID> players, String text) {
        for (UUID id : players) {
            PlayerRef ref = online(id);
            if (ref != null) ref.sendMessage(Message.raw(text));
        }
    }

}
