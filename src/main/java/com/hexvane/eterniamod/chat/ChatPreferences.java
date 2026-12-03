package com.hexvane.eterniamod.chat;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Each player's chosen channel, kept across logins in the {@code chat_channel} namespace.
 * Reads are cached while the player is online; a store transaction only happens on first use and on a switch.
 * Never call from the world thread: the first read may reach the database.
 */
public final class ChatPreferences {
    static final String NAMESPACE = "chat_channel";
    private final TransactionalStore store;
    private final Map<UUID, ChatChannel> cache = new ConcurrentHashMap<>();
    private volatile ChatChannel defaultChannel = ChatChannel.SERVER;

    public ChatPreferences(TransactionalStore store) { this.store = store; }

    public ChatChannel defaultChannel() { return defaultChannel; }
    public void setDefaultChannel(ChatChannel channel) { defaultChannel = channel; }

    /** The player's channel, or the default when they never chose one or the saved value is unknown. */
    public ChatChannel current(UUID player) {
        var cached = cache.get(player);
        if (cached != null) return cached;
        ChatChannel loaded = store.transaction(tx -> tx.find(NAMESPACE, player.toString())
            .flatMap(row -> ChatChannel.parse(row.value("channel"))).orElse(null));
        if (loaded == null) return defaultChannel;
        cache.putIfAbsent(player, loaded);
        return cache.get(player);
    }

    /** Remembers the choice. Returns the previous channel. */
    public ChatChannel select(UUID player, ChatChannel channel) {
        ChatChannel previous = current(player);
        store.transaction(tx -> {
            var row = tx.find(NAMESPACE, player.toString());
            var fields=new java.util.HashMap<>(row.map(TransactionalStore.Row::fields).orElse(Map.of()));
            fields.put("channel",channel.id());
            tx.save(NAMESPACE, player.toString(), row.map(TransactionalStore.Row::revision).orElse(0L), fields);
            return null;
        });
        cache.put(player, channel);
        return previous;
    }

    record Display(Size size, Fade fade) {
        static final Display DEFAULT = new Display(Size.MEDIUM, Fade.NORMAL);
        static Display from(Map<String,String> fields) {
            return new Display(parse(Size.class, fields.get("size"), Size.MEDIUM),
                parse(Fade.class, fields.get("fade"), Fade.NORMAL));
        }
        private static <E extends Enum<E>> E parse(Class<E> type,String value,E fallback) {
            for(E option:type.getEnumConstants()) if(option.name().equals(value)) return option;
            return fallback;
        }
    }
    enum Size {
        SMALL("Small",12), MEDIUM("Medium",15), LARGE("Large",19);
        final String label;
        final int pixels;
        Size(String label,int pixels) {this.label=label; this.pixels=pixels;}
    }
    enum Fade {
        SHORT("5 seconds",5000), NORMAL("9 seconds",9000), LONG("30 seconds",30000), ALWAYS("Always on",0);
        final String label;
        final long millis;
        Fade(String label,long millis) {this.label=label; this.millis=millis;}
    }

    Display display(UUID player) {
        return store.transaction(tx->tx.find(NAMESPACE,player.toString()).map(row->Display.from(row.fields())).orElse(Display.DEFAULT));
    }

    Display cycleDisplay(UUID player,boolean size) {
        return store.transaction(tx->{
            var row=tx.find(NAMESPACE,player.toString());
            var fields=new java.util.HashMap<>(row.map(TransactionalStore.Row::fields).orElse(Map.of()));
            var before=Display.from(fields);
            if(size) fields.put("size",Size.values()[(before.size.ordinal()+1)%Size.values().length].name());
            else fields.put("fade",Fade.values()[(before.fade.ordinal()+1)%Fade.values().length].name());
            tx.save(NAMESPACE,player.toString(),row.map(TransactionalStore.Row::revision).orElse(0L),fields);
            return Display.from(fields);
        });
    }

    /** Drops the cached value when the player leaves; the saved choice stays. */
    public void forget(UUID player) { cache.remove(player); }
}
