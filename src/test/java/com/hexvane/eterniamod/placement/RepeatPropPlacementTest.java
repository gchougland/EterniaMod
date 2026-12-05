package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RepeatPropPlacementTest {
    @Test void repeatPlacementReadsCommittedStockWithoutOpeningStorageAfterRestart() {
        var disk = new InMemoryStore();
        var services = new EterniaServices(disk);
        var owner = Owner.player(UUID.randomUUID());
        String content = "eternia:prop/cacti";
        services.ownership().grant(new OwnershipService.GrantRequest("earned",owner,content,OwnershipService.Kind.UNLOCK,1,null));
        var stored = services.provenance().recordVerifiedPlacement(UUID.randomUUID(), owner, owner.id(), UUID.randomUUID(),
            "eternia:prop/station_miner", "reserved", Map.of(), "station");
        services.provenance().acknowledgePacked(stored.id(), stored.revision(), "snapshot");
        var guarded = new TransactionalStore() {
            boolean readable = true;
            public <T> T transaction(java.util.function.Function<Transaction,T> work) {
                assertTrue(readable, "Checking the next copy must not use storage");
                return disk.transaction(work);
            }
        };
        var restarted = new EterniaServices(guarded);
        guarded.readable = false;
        assertTrue(PropWork.hasAnother(restarted, owner, "cacti"));
        assertTrue(PropWork.hasAnother(restarted, owner, "station_miner"));
        assertFalse(PropWork.hasAnother(restarted, Owner.player(UUID.randomUUID()), "cacti"));
    }

    @Test void spentLegacyDecorationGrantsAllowMoreCopiesOnlyForTheirActiveOwner() {
        var services = new EterniaServices(new InMemoryStore());
        var owner = Owner.player(UUID.randomUUID());
        String content = "eternia:prop/cacti";
        services.ownership().grant(new OwnershipService.GrantRequest("rank-reward",owner,content,OwnershipService.Kind.QUANTITY,1,null));
        services.ownership().reserve(owner,content,1,"legacy-placement");
        assertTrue(PropWork.hasAnother(services,owner,"cacti"));
        assertFalse(PropWork.hasAnother(services,Owner.guild(UUID.randomUUID()),"cacti"));
        services.ownership().revokeSource("rank-reward");
        assertFalse(PropWork.hasAnother(services,owner,"cacti"));
    }

    @Test void onlyUnusedCopiesInTheSelectedInventoryKeepPlacementOpen() {
        var services = new EterniaServices(new InMemoryStore());
        var actor = UUID.randomUUID();
        var owner = Owner.guild(UUID.randomUUID());
        String content = "eternia:prop/station_miner";
        services.ownership().grant(new OwnershipService.GrantRequest("spares",owner,content,OwnershipService.Kind.QUANTITY,2,null));
        services.ownership().reserve(owner,content,1,"first");
        assertTrue(PropWork.hasAnother(services,owner,"station_miner"));
        services.ownership().reserve(owner,content,1,"last");
        var item = services.provenance().recordVerifiedPlacement(UUID.randomUUID(),owner,actor,UUID.randomUUID(),content,"last",Map.of(),"placed");
        assertFalse(PropWork.hasAnother(services,owner,"station_miner"));
        var packed = services.provenance().acknowledgePacked(item.id(),item.revision(),"snapshot");
        assertTrue(PropWork.hasAnother(services,owner,"station_miner"));
        assertFalse(PropWork.hasAnother(services,Owner.player(actor),"station_miner"));
        services.provenance().acknowledgeRestored(item.id(),packed.revision(),UUID.randomUUID());
        assertFalse(PropWork.hasAnother(services,owner,"station_miner"));
        assertTrue(PropWork.hasAnother(services, owner, "ancient_chair"));
        assertTrue(PropWork.hasAnother(services, owner, "yard_tree_apple"));
    }
}
