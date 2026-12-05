package com.hexvane.eterniamod.inventory;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.LocalFileStore;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Crash cut points use native document revisions as evidence without loading the Hytale runtime. */
class NativeCustodyProtocolTest {
    @TempDir Path directory;
    @Test void delayedDeliverySaveCanBeRecoveredBeforeItsAcknowledgementRuns() {
        try (var store = new LocalFileStore(directory.resolve("delayed-delivery.data"))) {
            var services = new EterniaServices(store);
            var owner = Owner.player(UUID.randomUUID());
            var escrow = services.escrow();
            var deposit = escrow.prepareDeposit(owner, new EscrowService.Item("Ore_Iron", 3, "", true), "ore");
            escrow.acknowledgeNativeRemoval(deposit.id(), "removed");
            var delivery = escrow.withdraw(owner, deposit.id(), "collect");
            var attempt = UUID.randomUUID();
            escrow.beginNativeDelivery(owner, delivery.id(), attempt);
            var jobs = new ArrayDeque<Runnable>();
            var save = new java.util.concurrent.CompletableFuture<Void>();
            var result = NativeItemEscrow.acknowledgeSavedDelivery(save, jobs::addLast, services, owner, 2, delivery.id(), attempt);
            assertFalse(result.isDone());
            assertTrue(jobs.isEmpty());
            assertEquals("HANDOFF", escrow.delivery(owner, delivery.id()).state());
            save.complete(null);
            String marker = "delivery." + delivery.id();
            var evidence = new org.bson.BsonDocument(marker, new org.bson.BsonString(attempt.toString()));
            assertEquals(Set.of(marker), NativeItemEscrow.reconcile(services, owner, 2, evidence));
            jobs.removeFirst().run();
            assertTrue(result.join());
            assertEquals("DELIVERED", escrow.delivery(owner, delivery.id()).state());
            assertThrows(DomainException.class, () -> escrow.beginNativeDelivery(owner, delivery.id(), UUID.randomUUID()));
        }
    }
    @Test void reconnectBeforeDelayedDepositAcknowledgementCreditsTheSavedStackOnce() {
        try (var store = new LocalFileStore(directory.resolve("delayed-deposit.data"))) {
            var services = new EterniaServices(store);
            var escrow = services.escrow();
            var owner = Owner.player(UUID.randomUUID());
            var deposit = escrow.prepareDeposit(owner, new EscrowService.Item("Ore_Iron", 3, "", true), "native:deposit1");
            var save = new java.util.concurrent.CompletableFuture<Void>();
            var jobs = new ArrayDeque<Runnable>();
            var acknowledgement = NativeItemEscrow.acknowledgeSavedDeposit(save, jobs::addLast, services, owner, 1, deposit.id(), "deposit1");
            assertFalse(acknowledgement.isDone());
            assertTrue(jobs.isEmpty());
            assertEquals("AWAITING_NATIVE_REMOVAL", escrow.find(deposit.id()).orElseThrow().state());
            save.complete(null);
            var marker = "deposit." + deposit.id();
            var evidence = new org.bson.BsonDocument(marker, new org.bson.BsonString("deposit1"));
            assertEquals(Set.of(marker), NativeItemEscrow.reconcile(services, owner, 1, evidence));
            jobs.removeFirst().run();
            assertEquals(deposit.id(), acknowledgement.join());
            assertEquals("AVAILABLE", escrow.find(deposit.id()).orElseThrow().state());
            assertEquals(3, escrow.find(deposit.id()).orElseThrow().item().quantity());
        }
    }
    @Test void failedLoginRollsBackTransferAcknowledgementsButKeepsTheNewInventoryCheckpoint() {
        Path file = directory.resolve("login.data");
        Owner owner = Owner.player(UUID.randomUUID());
        UUID attempt = UUID.randomUUID();
        String depositId, deliveryId;
        var evidence = new org.bson.BsonDocument();
        try (var store = new LocalFileStore(file)) {
            var services = new EterniaServices(store);
            var escrow = services.escrow();
            var item = new EscrowService.Item("Ore_Iron", 1, "", true);
            var previous = escrow.prepareDeposit(owner, item, "previous");
            escrow.acknowledgeNativeRemoval(previous.id(), "previousProof");
            deliveryId = escrow.withdraw(owner, previous.id(), "withdraw").id();
            escrow.beginNativeDelivery(owner, deliveryId, attempt);
            depositId = escrow.prepareDeposit(owner, item, "current").id();
            evidence.put("deposit." + depositId, new org.bson.BsonString("currentProof"));
            evidence.put("delivery." + deliveryId, new org.bson.BsonString("wrong attempt"));
            assertThrows(IllegalStateException.class, () -> NativeItemEscrow.reconcile(services, owner, 3, evidence));
        }
        try (var store = new LocalFileStore(file)) {
            var services = new EterniaServices(store);
            var escrow = services.escrow();
            assertThrows(DomainException.class, () -> escrow.verifyNativeInventoryCheckpoint(owner, 2));
            assertEquals("AWAITING_NATIVE_REMOVAL", escrow.find(depositId).orElseThrow().state());
            assertEquals("HANDOFF", escrow.recoveryDeliveries(owner, Set.of()).getFirst().state());
            evidence.put("delivery." + deliveryId, new org.bson.BsonString(attempt.toString()));
            var expected = Set.of("deposit." + depositId, "delivery." + deliveryId);
            assertEquals(expected, NativeItemEscrow.reconcile(services, owner, 3, evidence));
            assertEquals(expected, NativeItemEscrow.reconcile(services, owner, 3, evidence));
            assertEquals("AVAILABLE", escrow.find(depositId).orElseThrow().state());
            assertEquals("DELIVERED", escrow.deliveries(owner).getFirst().state());
        }
    }
    @Test void crashAfterNativeInsertionBeforeDomainAckRecoversOnceAndRejectsOlderBackup(){
        Path file=directory.resolve("custody.data");Owner owner=Owner.player(UUID.randomUUID());UUID attempt=UUID.randomUUID();String deliveryId;
        try(var store=new LocalFileStore(file)){
            var escrow=new EterniaServices(store).escrow();var deposit=escrow.prepareDeposit(owner,new EscrowService.Item("Ore_Iron",3,"",true),"native-removal");
            escrow.acknowledgeNativeInventoryCheckpoint(owner,1);escrow.acknowledgeNativeRemoval(deposit.id(),"native-removal");
            deliveryId=escrow.withdraw(owner,deposit.id(),"withdraw").id();escrow.beginNativeDelivery(owner,deliveryId,attempt);
            // A database from before the handoff index existed.
            store.transaction(tx->{tx.clear("native_delivery_handoffs");return null;});
            // Native document revision 2 contains the inserted stack and exact attempt marker.
            // Process stops before either its checkpoint or delivery acknowledgement commits.
        }
        try(var store=new LocalFileStore(file)){
            var escrow=new EterniaServices(store).escrow();escrow.prepareHandoffIndex();
            assertEquals(deliveryId,escrow.recoveryDeliveries(owner,Set.of()).getFirst().id());
            assertTrue(escrow.recoveryDeliveries(Owner.player(UUID.randomUUID()),Set.of(deliveryId)).isEmpty());
            escrow.verifyNativeInventoryCheckpoint(owner,2);escrow.acknowledgeNativeInventoryCheckpoint(owner,2);
            assertEquals("DELIVERED",escrow.resolveNativeDelivery(deliveryId,attempt,EscrowService.NativeOutcome.INSERTED).state());
            assertEquals("DELIVERED",escrow.resolveNativeDelivery(deliveryId,attempt,EscrowService.NativeOutcome.INSERTED).state());
            assertThrows(DomainException.class,()->escrow.beginNativeDelivery(owner,deliveryId,UUID.randomUUID()));
            assertTrue(escrow.recoveryDeliveries(owner,Set.of()).isEmpty());
            assertEquals("DELIVERED",escrow.recoveryDeliveries(owner,Set.of(deliveryId)).getFirst().state());
        }
        try(var store=new LocalFileStore(file)){
            var escrow=new EterniaServices(store).escrow();assertThrows(DomainException.class,()->escrow.verifyNativeInventoryCheckpoint(owner,1));
            assertDoesNotThrow(()->escrow.verifyNativeInventoryCheckpoint(owner,2));assertEquals("DELIVERED",escrow.deliveries(owner).getFirst().state());
        }
    }
    @Test void ambiguousNativeMutationStaysQuarantinedAcrossRestartEvenWithANewerDocument(){
        Path file=directory.resolve("uncertain.data");Owner owner=Owner.player(UUID.randomUUID());
        try(var store=new LocalFileStore(file)){var escrow=new EterniaServices(store).escrow();escrow.acknowledgeNativeInventoryCheckpoint(owner,4);escrow.quarantineNativeInventory(owner,"delivery:uncertain");}
        try(var store=new LocalFileStore(file)){var escrow=new EterniaServices(store).escrow();assertThrows(DomainException.class,()->escrow.verifyNativeInventoryCheckpoint(owner,5));assertThrows(DomainException.class,()->escrow.acknowledgeNativeInventoryCheckpoint(owner,5));}
    }
    @Test void checkpointCannotRegressOrAffectAnotherPlayersInventory(){
        try(var store=new LocalFileStore(directory.resolve("owners.data"))){var escrow=new EterniaServices(store).escrow();Owner first=Owner.player(UUID.randomUUID()),second=Owner.player(UUID.randomUUID());
            escrow.acknowledgeNativeInventoryCheckpoint(first,8);assertThrows(DomainException.class,()->escrow.acknowledgeNativeInventoryCheckpoint(first,7));assertDoesNotThrow(()->escrow.verifyNativeInventoryCheckpoint(second,0));}
    }
}
