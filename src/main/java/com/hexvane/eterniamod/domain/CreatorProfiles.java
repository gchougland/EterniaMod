package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * What a creator shows beside their name in chat: the platform they stream or post on, kept across logins, and whether
 * they say they are live, kept in memory until they leave. Only players with the Streamer rank or an approved creator's
 * Herald title have either. Never call the storage methods from a world thread; {@link #live} reads memory only.
 */
public final class CreatorProfiles extends DomainSupport {
    static final String NAMESPACE = "creator_profile";
    private static final String STREAMER = "streamer";

    public enum Platform {
        YOUTUBE("youtube", "YouTube"), TWITCH("twitch", "Twitch");
        private final String id, label;
        Platform(String id, String label) { this.id = id; this.label = label; }
        public String id() { return id; }
        public String label() { return label; }
        static Optional<Platform> find(String id) {
            for (Platform platform : values()) if (platform.id.equals(id)) return Optional.of(platform);
            return Optional.empty();
        }
    }

    private final OwnershipService ownership;
    /** Platforms of players online now, so a chat line costs no storage read after the first. */
    private final Map<UUID, Optional<Platform>> platforms = new ConcurrentHashMap<>();
    private final Set<UUID> live = ConcurrentHashMap.newKeySet();

    CreatorProfiles(TransactionalStore store, Clock clock, Supplier<UUID> ids, OwnershipService ownership) {
        super(store, clock, ids);
        this.ownership = ownership;
    }

    /** The platform whose picture the player shows, or empty. The first read per login may reach storage. */
    public Optional<Platform> platform(UUID player) {
        Objects.requireNonNull(player);
        var known = platforms.get(player);
        if (known != null) return known;
        Optional<Platform> loaded = store.transaction(tx -> creator(tx, player)
            ? tx.find(NAMESPACE, player.toString()).flatMap(row -> Platform.find(row.value("platform"))) : Optional.<Platform>empty());
        platforms.put(player, loaded);
        return loaded;
    }

    /** Chooses the platform to show, or none when null. */
    public void choose(UUID player, Platform platform) {
        Objects.requireNonNull(player);
        store.transaction(tx -> {
            requireCreator(tx, player);
            var row = tx.find(NAMESPACE, player.toString());
            if (platform == null) row.ifPresent(saved -> tx.delete(NAMESPACE, saved.key(), saved.revision()));
            else tx.save(NAMESPACE, player.toString(), row.map(TransactionalStore.Row::revision).orElse(0L), Map.of("platform", platform.id()));
            return null;
        });
        platforms.put(player, Optional.ofNullable(platform));
    }

    /** Turns the live mark on, or off when it was on. Returns whether it is on now. */
    public boolean toggleLive(UUID player) {
        Objects.requireNonNull(player);
        if (live.remove(player)) return false;
        store.transaction(tx -> { requireCreator(tx, player); return null; });
        live.add(player);
        return true;
    }

    public boolean live(UUID player) { return live.contains(player); }

    /** The player left, or lost what made them a creator: drops the live mark and reads the platform again next time. */
    public void forget(UUID player) { live.remove(player); platforms.remove(player); }

    private void requireCreator(TransactionalStore.Transaction tx, UUID player) {
        require(creator(tx, player), DomainException.Code.FORBIDDEN, "Only creators can do that. Ask a moderator for the Streamer rank.");
    }

    private boolean creator(TransactionalStore.Transaction tx, UUID player) {
        return tx.find(RankService.NAMESPACE, player.toString()).filter(row -> row.fields().containsKey(STREAMER)).isPresent()
            || ownership.approvedCreator(tx, player);
    }
}
