package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RepeatPropPlacementTest {
    @Test void spentLegacyDecorationGrantsAllowMoreCopiesOnlyForTheirActiveOwner() {
        var services = new EterniaServices(new InMemoryStore());
        var owner = Owner.player(UUID.randomUUID());
        String content = "eternia:prop/cacti";
        services.ownership().grant(new OwnershipService.GrantRequest("rank-reward",owner,content,OwnershipService.Kind.QUANTITY,1,null));
        services.ownership().reserve(owner,content,1,"legacy-placement");
        assertTrue(PropWork.spareCopy(services,owner,content));
        assertFalse(PropWork.spareCopy(services,Owner.guild(UUID.randomUUID()),content));
        services.ownership().revokeSource("rank-reward");
        assertFalse(PropWork.spareCopy(services,owner,content));
    }

    @Test void onlyUnusedCopiesInTheSelectedInventoryKeepPlacementOpen() {
        var services = new EterniaServices(new InMemoryStore());
        var actor = UUID.randomUUID();
        var owner = Owner.guild(UUID.randomUUID());
        String content = "eternia:prop/station_miner";
        services.ownership().grant(new OwnershipService.GrantRequest("spares",owner,content,OwnershipService.Kind.QUANTITY,2,null));
        services.ownership().reserve(owner,content,1,"first");
        assertTrue(PropWork.spareCopy(services,owner,content));
        services.ownership().reserve(owner,content,1,"last");
        var item = services.provenance().recordVerifiedPlacement(UUID.randomUUID(),owner,actor,UUID.randomUUID(),content,"last",Map.of(),"placed");
        assertFalse(PropWork.spareCopy(services,owner,content));
        var packed = services.provenance().acknowledgePacked(item.id(),item.revision(),"snapshot");
        assertTrue(PropWork.spareCopy(services,owner,content));
        assertFalse(PropWork.spareCopy(services,Owner.player(actor),content));
        services.provenance().acknowledgeRestored(item.id(),packed.revision(),UUID.randomUUID());
        assertFalse(PropWork.spareCopy(services,owner,content));
        assertTrue(PropWork.hasAnother(services, owner, "ancient_chair").join());
        assertTrue(PropWork.hasAnother(services, owner, "yard_tree_apple").join());
    }
}
