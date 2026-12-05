package com.hexvane.eterniamod.inventory;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hypixel.hytale.codec.ExtraInfo;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.playerdata.DiskPlayerStorageProvider;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.bson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import com.hexvane.eterniamod.runtime.WorkerPools;

/** World-thread native item custody. Database acknowledgements follow the forced inventory+receipt save. */
public final class NativeItemEscrow {
    public static final String ECONOMY_AGE = "EterniaLootEconomyAge";
    private final EterniaModPlugin plugin;
    private final Set<UUID> transferring = ConcurrentHashMap.newKeySet();
    private final Map<UUID,Object> recoveredSessions=new ConcurrentHashMap<>();
    public NativeItemEscrow(EterniaModPlugin plugin){this.plugin=plugin;}
    /** The parts of a player's inventory items can be taken from. */
    public enum Section { HOTBAR, STORAGE, BACKPACK }

    /** A stack in the player's inventory, as offered for mail. */
    public record BagStack(Section section,short slot,String itemId,int quantity,boolean sendable) {}

    public CompletableFuture<String> depositHand(Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        var hotbar=store.getComponent(ref,InventoryComponent.Hotbar.getComponentType());
        if(hotbar==null)throw new IllegalStateException("Hotbar unavailable");
        short slot=hotbar.getActiveSlot();ItemStack item=hotbar.getInventory().getItemStack(slot);
        if(ItemStack.isEmpty(item))throw new IllegalArgumentException("Hold the item stack you want to deposit.");
        return depositSlot(ref,store,player,Section.HOTBAR,slot,item.getItemId(),item.getQuantity());
    }

    /**
     * Moves {@code quantity} of the stack in one inventory slot into the player's saved market storage and returns its
     * escrow id. The slot must still hold {@code expectedItemId}; nothing moves if it changed. World thread.
     */
    public CompletableFuture<String> depositSlot(Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,Section section,short slot,String expectedItemId,int quantity) {
        requireSession(ref,store,player);
        var container=container(ref,store,section);
        if(container==null||slot<0||slot>=container.getCapacity())throw new IllegalStateException("That inventory slot is unavailable.");
        ItemStack item=container.getItemStack(slot);
        if(ItemStack.isEmpty(item)||!item.getItemId().equals(expectedItemId))throw new IllegalStateException("Your inventory changed. Nothing was sent.");
        if(quantity<1||quantity>item.getQuantity())throw new IllegalStateException("You no longer have that many. Nothing was sent.");
        BsonDocument encoded=ItemStack.CODEC.encode(item.withQuantity(quantity),new ExtraInfo());
        if(!sendable(item))throw new IllegalArgumentException("Account-bound housing and collection tokens cannot be traded.");
        if(!encoded.equals(ItemStack.CODEC.encode(ItemStack.CODEC.decode(encoded,new ExtraInfo()),new ExtraInfo())))throw new IllegalStateException("This item cannot be transferred without losing metadata.");
        var world = store.getExternalData().getWorld();
        UUID actor = player.getUuid();
        Owner owner = Owner.player(actor);
        String source = UUID.randomUUID().toString();
        var payload = new EscrowService.Item(expectedItemId, quantity,
            Base64.getEncoder().encodeToString(encoded.toJson().getBytes(StandardCharsets.UTF_8)), true);
        String economyAge = item.getFromMetadataOrNull(ECONOMY_AGE, com.hypixel.hytale.codec.Codec.STRING);
        var services = plugin.getServices();
        long revision = receipts(ref,store).revision();
        var worker = RECOVERY.get();
        if (!transferring.add(actor)) throw new IllegalStateException("Wait for your current item transfer to finish.");
        try {
            return CompletableFuture.supplyAsync(() -> services.batch(() -> {
                services.escrow().verifyNativeInventoryCheckpoint(owner, revision);
                return services.escrow().prepareDeposit(owner, payload, "native:"+source, economyAge);
            }), worker).thenComposeAsync(escrow -> {
                requireSession(ref,store,player);
                var markers = receipts(ref,store);
                var current = container(ref,store,section);
                if (markers.revision() != revision || current != container || !item.equals(current.getItemStack(slot)))
                    throw new IllegalStateException("Your inventory changed. Nothing was sent.");
                String operation = "deposit."+escrow.id();
                markers.beginMutation(operation);
                boolean removed;
                try {
                    removed = current.removeItemStackFromSlot(slot,item,quantity,true,true).succeeded();
                } catch (RuntimeException uncertain) {
                    disconnect(player);
                    return CompletableFuture.<String>supplyAsync(() -> {
                        quarantine(player,operation,uncertain);
                        throw uncertain;
                    }, worker);
                }
                markers.mutationResolved();
                if (!removed) throw new IllegalStateException("Your inventory changed. Nothing was sent.");
                markers.values().put(operation,new BsonString(source));
                long savedRevision = markers.revision();
                CompletableFuture<Void> saved;
                try {
                    saved = store.getComponent(ref,Player.getComponentType()).saveConfig(world,
                        NativeInventorySnapshot.forImmediateSave(ref,store),true);
                } catch (RuntimeException failure) {
                    disconnect(player);
                    throw failure;
                }
                return acknowledgeSavedDeposit(saved,worker,services,owner,savedRevision,escrow.id(),source).whenComplete((id,failure) -> {
                    if (failure != null) disconnect(player);
                }).thenApplyAsync(id -> {
                    if (ref.isValid() && ref.equals(player.getReference())) markers.values().remove(operation);
                    return id;
                },world);
            },world).whenComplete((id,failure) -> transferring.remove(actor));
        } catch (RuntimeException rejected) {
            transferring.remove(actor);
            throw rejected;
        }
    }

    static CompletableFuture<String> acknowledgeSavedDeposit(CompletableFuture<Void> saved, Executor worker,
            EterniaServices services, Owner owner, long revision, String escrowId, String source) {
        return saved.copy().orTimeout(15,TimeUnit.SECONDS).thenApplyAsync(ignored -> services.batch(() -> {
            services.escrow().acknowledgeNativeInventoryCheckpoint(owner,revision);
            services.escrow().acknowledgeNativeRemoval(escrowId,source);
            return escrowId;
        }),worker);
    }

    /** True when a stack may leave its owner: not an Eternia token and not bound to the account. */
    public static boolean sendable(ItemStack item) {
        if(ItemStack.isEmpty(item)||item.getItemId().startsWith("Eternia_"))return false;
        BsonDocument encoded=ItemStack.CODEC.encode(item,new ExtraInfo());
        return !(encoded.get("Metadata") instanceof BsonDocument metadata&&metadata.containsKey("EterniaBound"));
    }

    /** Every stack in the player's hotbar, storage and backpack, in that order. World thread. */
    public static List<BagStack> bag(Ref<EntityStore> ref,Store<EntityStore> store) {
        var out=new ArrayList<BagStack>();
        for(Section section:Section.values()){
            var container=container(ref,store,section);if(container==null)continue;
            for(short slot=0;slot<container.getCapacity();slot++){var item=container.getItemStack(slot);
                if(!ItemStack.isEmpty(item))out.add(new BagStack(section,slot,item.getItemId(),item.getQuantity(),sendable(item)));}
        }
        return out;
    }

    /** Room for all of these stacks at once in the player's inventory. World thread. */
    public static boolean hasRoom(Ref<EntityStore> ref,Store<EntityStore> store,List<ItemStack> items) {
        var inventory=InventoryComponent.getCombined(store,ref,InventoryComponent.EVERYTHING);
        return inventory!=null&&(items.isEmpty()||inventory.canAddItemStacks(items));
    }

    private static com.hypixel.hytale.server.core.inventory.container.ItemContainer container(Ref<EntityStore> ref,Store<EntityStore> store,Section section) {
        InventoryComponent component=switch(section){
            case HOTBAR->store.getComponent(ref,InventoryComponent.Hotbar.getComponentType());
            case STORAGE->store.getComponent(ref,InventoryComponent.Storage.getComponentType());
            case BACKPACK->store.getComponent(ref,InventoryComponent.Backpack.getComponentType());
        };
        return component==null?null:component.getInventory();
    }

    /** The item stack held in an escrow record, at its remaining quantity. */
    public static ItemStack escrowStack(EscrowService.Escrow escrow) {
        var value=BsonDocument.parse(new String(Base64.getDecoder().decode(escrow.item().metadataBase64()),StandardCharsets.UTF_8));
        return ItemStack.CODEC.decode(value,new ExtraInfo()).withQuantity(Math.toIntExact(Math.max(1,escrow.remaining())));
    }

    /** The item stack a delivery would put in the inventory. */
    public static ItemStack deliveryStack(EscrowService.Delivery delivery) {
        var value=BsonDocument.parse(new String(Base64.getDecoder().decode(delivery.item().metadataBase64()),StandardCharsets.UTF_8));
        return ItemStack.CODEC.decode(value,new ExtraInfo()).withQuantity(Math.toIntExact(delivery.item().quantity()));
    }

    public CompletableFuture<Boolean> claim(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, String deliveryId) {
        try {
            requireSession(ref, store, player);
            var world = store.getExternalData().getWorld();
            var owner = Owner.player(player.getUuid());
            var worker = RECOVERY.get();
            long revision = receipts(ref, store).revision();
            UUID attempt = UUID.randomUUID();
            if (!transferring.add(owner.id())) throw new IllegalStateException("Wait for your current item transfer to finish.");
            try {
                var services = plugin.getServices();
                return CompletableFuture.supplyAsync(() -> services.batch(() -> {
                    var escrow = services.escrow();
                    escrow.verifyNativeInventoryCheckpoint(owner, revision);
                    var delivery = escrow.delivery(owner, deliveryId);
                    if (delivery.state().equals("DELIVERED")) return delivery;
                    return escrow.beginNativeDelivery(owner, deliveryId, attempt);
                }), worker).thenComposeAsync(delivery -> {
                    if (delivery.state().equals("DELIVERED")) return CompletableFuture.completedFuture(true);
                    String operation = "delivery." + deliveryId;
                    boolean mutating = false;
                    try {
                        requireSession(ref, store, player);
                        var markers = receipts(ref, store);
                        if (markers.revision() != revision) throw new IllegalStateException("Your inventory changed. Try again.");
                        var item = deliveryStack(delivery);
                        if (!item.getItemId().equals(delivery.item().itemId())) throw new IllegalStateException("Delivery metadata does not match its item.");
                        var inventory = InventoryComponent.getCombined(store, ref, InventoryComponent.EVERYTHING);
                        if (inventory != null && inventory.canAddItemStack(item)) {
                            markers.beginMutation(operation);
                            mutating = true;
                            var result = inventory.addItemStack(item, true, false, true);
                            if (result.succeeded()) {
                                if (!ItemStack.isEmpty(result.getRemainder())) throw new IllegalStateException("Partial inventory insertion");
                                markers.values().put(operation, new BsonString(attempt.toString()));
                                markers.mutationResolved();
                                var saved = store.getComponent(ref, Player.getComponentType()).saveConfig(world,
                                    NativeInventorySnapshot.forImmediateSave(ref, store), true);
                                return acknowledgeSavedDelivery(saved, worker, services, owner, markers.revision(), deliveryId, attempt)
                                    .whenComplete((ok, failure) -> { if (failure != null) disconnect(player); })
                                    .thenApplyAsync(ok -> {
                                        if (ref.isValid() && ref.equals(player.getReference())) markers.values().remove(operation);
                                        return ok;
                                    }, world);
                            }
                            markers.mutationResolved();
                        }
                    } catch (RuntimeException failure) {
                        if (mutating) {
                            boolean uncertain = receipts(ref, store).values().containsKey("uncertain");
                            disconnect(player);
                            return CompletableFuture.<Boolean>supplyAsync(() -> {
                                if (uncertain) quarantine(player, operation, failure);
                                throw failure;
                            }, worker);
                        }
                        return CompletableFuture.<Boolean>supplyAsync(() -> {
                            services.escrow().resolveNativeDelivery(deliveryId, attempt, EscrowService.NativeOutcome.NOT_INSERTED);
                            throw failure;
                        }, worker);
                    }
                    return CompletableFuture.supplyAsync(() -> {
                        services.escrow().resolveNativeDelivery(deliveryId, attempt, EscrowService.NativeOutcome.NOT_INSERTED);
                        return false;
                    }, worker);
                }, world).whenComplete((ok, failure) -> transferring.remove(owner.id()));
            } catch (RuntimeException rejected) {
                transferring.remove(owner.id());
                throw rejected;
            }
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    static CompletableFuture<Boolean> acknowledgeSavedDelivery(CompletableFuture<Void> saved, Executor worker,
            EterniaServices services, Owner owner, long revision, String deliveryId, UUID attempt) {
        return saved.copy().orTimeout(15, TimeUnit.SECONDS).thenApplyAsync(ignored -> services.batch(() -> {
            services.escrow().acknowledgeNativeInventoryCheckpoint(owner, revision);
            services.escrow().resolveNativeDelivery(deliveryId, attempt, EscrowService.NativeOutcome.INSERTED);
            return true;
        }), worker);
    }
    private static final WorkerPools.Key<ExecutorService> RECOVERY = new WorkerPools.Key<>("Inventory login recovery",
        WorkerPools.Phase.STORAGE, () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
            Thread.ofPlatform().daemon().name("eternia-inventory-recovery").factory()));

    /** Hytale waits for this future while the holder is detached, before any player can use its inventory. */
    public CompletableFuture<Void> recoverLoadedInventory(Holder<EntityStore> holder, PlayerRef player) {
        var connection = player.getPacketHandler();
        if (recoveredSessions.get(player.getUuid()) == connection) return CompletableFuture.completedFuture(null);
        try {
            requireStorage();
            var markers = holder.ensureAndGetComponent(InventoryReceipts.type());
            var evidence = markers.values().clone();
            long revision = markers.revision();
            Owner owner = Owner.player(player.getUuid());
            var services = plugin.getServices();
            return CompletableFuture.supplyAsync(() -> reconcile(services, owner, revision, evidence), RECOVERY.get())
                .thenAccept(cleared -> {
                    if (!connection.stillActive()) return;
                    cleared.forEach(markers.values()::remove);
                    recoveredSessions.put(player.getUuid(), connection);
                    if (!connection.stillActive()) recoveredSessions.remove(player.getUuid(), connection);
                });
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    static Set<String> reconcile(EterniaServices services, Owner owner, long revision, BsonDocument evidence) {
        if (evidence.containsKey("uncertain")) throw new IllegalStateException("An interrupted native mutation needs administrator review");
        var escrow = services.escrow();
        // Even if a receipt fails validation below, an older inventory must remain unusable.
        escrow.acknowledgeNativeInventoryCheckpoint(owner, revision);
        return services.batch(() -> {
            var cleared = new HashSet<String>();
            var marked = new HashSet<String>();
            for (var entry : evidence.entrySet()) {
                String key = entry.getKey();
                if (key.startsWith("deposit.")) {
                    String id = key.substring("deposit.".length());
                    var deposit = escrow.find(id).orElseThrow();
                    if (!deposit.owner().equals(owner)) throw new IllegalStateException("Deposit receipt belongs to another inventory");
                    escrow.acknowledgeNativeRemoval(id, entry.getValue().asString().getValue());
                    cleared.add(key);
                } else if (key.startsWith("delivery.")) {
                    marked.add(key.substring("delivery.".length()));
                }
            }
            for (var delivery : escrow.recoveryDeliveries(owner, marked)) {
                String key = "delivery." + delivery.id();
                var marker = evidence.getString(key, null);
                if (delivery.state().equals("READY") && marker != null)
                    throw new IllegalStateException("A ready delivery has an unexpected native insertion receipt");
                if (delivery.state().equals("HANDOFF")) {
                    if (marker != null && !marker.getValue().equals(delivery.attemptId().toString()))
                        throw new IllegalStateException("Native delivery receipt does not match its pending attempt");
                    escrow.resolveNativeDelivery(delivery.id(), delivery.attemptId(),
                        marker == null ? EscrowService.NativeOutcome.NOT_INSERTED : EscrowService.NativeOutcome.INSERTED);
                }
                if (delivery.state().equals("DELIVERED") || delivery.state().equals("HANDOFF")) cleared.add(key);
            }
            return Set.copyOf(cleared);
        });
    }
    public void forgetSession(PlayerRef player){recoveredSessions.remove(player.getUuid(),player.getPacketHandler());}
    private void requireSession(Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        store.assertThread();requireStorage();
        if(!ref.isValid() || !ref.equals(player.getReference()) || !player.getPacketHandler().stillActive()
            || recoveredSessions.get(player.getUuid())!=player.getPacketHandler())
            throw new IllegalStateException("Your inventory is still being recovered. Reconnect if this persists.");
        var actual=store.getComponent(ref,PlayerRef.getComponentType());
        if(actual==null||!actual.getUuid().equals(player.getUuid()))throw new IllegalStateException("Inventory player identity changed");
        if(!store.getExternalData().getWorld().getWorldConfig().isSavingPlayers())throw new IllegalStateException("Item transfers require a world that saves player inventory");
        if(Universe.get().isSavingLocked())throw new IllegalStateException("A server backup is in progress. Try the transfer again shortly.");
    }
    private static void requireStorage(){if(Universe.get().getPlayerStorage().getClass()!=DiskPlayerStorageProvider.DiskPlayerStorage.class)throw new IllegalStateException("This player storage provider has not been verified for native item custody");}
    private void quarantine(PlayerRef player,String operation,RuntimeException failure) {
        try{plugin.getServices().escrow().quarantineNativeInventory(Owner.player(player.getUuid()),operation);}
        catch(RuntimeException guardFailure){failure.addSuppressed(guardFailure);}
    }
    private static InventoryReceipts receipts(Ref<EntityStore> ref,Store<EntityStore> store) {
        var value=store.getComponent(ref,InventoryReceipts.type());if(value==null){value=new InventoryReceipts();store.putComponent(ref,InventoryReceipts.type(),value);}return value;
    }
    private void disconnect(PlayerRef player) {
        forgetSession(player);
        // The queued storage write keeps its own barrier until real completion. Reconnect loads wait for it.
        player.getPacketHandler().disconnect(com.hypixel.hytale.server.core.Message.raw("Eternia could not confirm inventory custody. Reconnect to recover the transfer; contact an administrator if this repeats."));
    }
}
