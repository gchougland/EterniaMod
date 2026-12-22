package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HouseUnlocksTest {
    @Test void aGuildHouseBoughtByAMemberIsUsableOnTheEstateByThatMemberOnly() {
        var services = new EterniaServices(new InMemoryStore());
        UUID buyer = UUID.randomUUID(), other = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(buyer, "Buyer");
        services.accounts().recordAuthenticatedLogin(other, "Other");
        Owner guild = Owner.guild(services.guilds().create(buyer, "House Buyers", "create").id());
        String hall = "eternia:house/guild_hall";
        assertFalse(HouseUnlocks.usable(services, guild, buyer, hall));
        services.ownership().grant(new OwnershipService.GrantRequest("order", Owner.player(buyer), hall, OwnershipService.Kind.UNLOCK, 1, null));
        assertTrue(HouseUnlocks.usable(services, guild, buyer, hall));
        assertTrue(HouseUnlocks.usable(services, guild, buyer).contains(hall));
        assertFalse(HouseUnlocks.usable(services, guild, other, hall));
        assertFalse(HouseUnlocks.usable(services, guild, null, hall));
        assertFalse(HouseUnlocks.usable(services, Owner.player(other), buyer, hall), "a personal plot never borrows a visitor's houses");
    }

    @Test void guildHousesStandOnEstatesAndHomesOnPersonalPlots() {
        Owner guild = Owner.guild(UUID.randomUUID()), player = Owner.player(UUID.randomUUID());
        assertTrue(HouseUnlocks.fits("guild", guild));
        assertFalse(HouseUnlocks.fits("guild", player));
        assertTrue(HouseUnlocks.fits("personal", player));
        assertFalse(HouseUnlocks.fits("personal", guild));
    }
}
