package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Which house styles a player may place on a plot. A guild house bought in the Crown Shop belongs to the player who paid
 * for it, so on a guild estate the styles of the guild and of the player placing the house both count. Whether that
 * player may build on the estate is checked separately. Reads storage: call from a worker.
 */
public final class HouseUnlocks {
    private HouseUnlocks() {}

    public static boolean usable(EterniaServices services, Owner plotOwner, UUID actor, String content) {
        if (services.ownership().owns(plotOwner, content)) return true;
        return plotOwner.kind() == Owner.Kind.GUILD && actor != null && services.ownership().owns(Owner.player(actor), content);
    }

    /** Everything {@link #usable} allows, for lists. */
    public static Set<String> usable(EterniaServices services, Owner plotOwner, UUID actor) {
        var content = new HashSet<>(services.ownership().ownedContent(plotOwner));
        if (plotOwner.kind() == Owner.Kind.GUILD && actor != null) content.addAll(services.ownership().ownedContent(Owner.player(actor)));
        return Set.copyOf(content);
    }

    /** Guild houses stand on guild estates and personal houses on personal plots. */
    public static boolean fits(String housingKind, Owner plotOwner) {
        return "guild".equals(housingKind) == (plotOwner.kind() == Owner.Kind.GUILD);
    }
}
