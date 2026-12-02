package com.hexvane.eterniamod.housing.relocation;
import org.bson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
final class NativeSnapshotFormatTest {
    @Test void aBusyMoveVerifierHandsTheCheckBackToTheWorkerExactlyOnce() throws Exception {
        var checkThread=new java.util.concurrent.atomic.AtomicReference<Thread>();
        Runnable check=()->assertTrue(checkThread.compareAndSet(null,Thread.currentThread()));
        var occupied=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        try(var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
            var verifier=new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<>())) {
            var waiting=verifier.submit(()->{occupied.countDown();release.await();return null;});
            try {
                assertTrue(occupied.await(3,java.util.concurrent.TimeUnit.SECONDS));
                var handoff=NativeSnapshotStore.scheduleMoveCheck(verifier,check);
                assertNull(checkThread.get());
                var workerThread=worker.submit(()->{handoff.run();return Thread.currentThread();}).get();
                assertSame(workerThread,checkThread.get());
            } finally {release.countDown();}
            waiting.get();
            checkThread.set(null);
            var ran=new java.util.concurrent.CountDownLatch(1);
            NativeSnapshotStore.scheduleMoveCheck(worker,()->{check.run();ran.countDown();}).run();
            assertTrue(ran.await(3,java.util.concurrent.TimeUnit.SECONDS));
            assertNotSame(Thread.currentThread(),checkThread.get());
        }
    }

    @Test void expandedPlotsUseOnlyTheirOwnedColumnsForTheSnapshotBudget() {
        var grid=com.hexvane.eterniamod.hexplots.HexLattice.DEFAULT;
        var personal=com.hexvane.eterniamod.hexplots.PlotCells.parse(grid.id(),
            "119:1;120:1;121:1;122:1;123:1;119:2;120:2;121:2;122:2;121:3");
        var bounds=NativeSnapshotStore.Bounds.forCells(personal,48,160);
        assertTrue(bounds.maskedColumns()>0);
        assertThrows(IllegalArgumentException.class,()->new NativeSnapshotStore.Bounds(
            bounds.minX(),48,bounds.minZ(),bounds.maxX(),160,bounds.maxZ()));
        assertEquals(bounds,bounds.at(bounds.origin()));
        var guild=com.hexvane.eterniamod.hexplots.PlotCells.of(grid,java.util.stream.IntStream.range(0,22)
            .mapToObj(i->new com.hexvane.eterniamod.hexplots.HexCoord(i,0)).toList());
        assertDoesNotThrow(()->NativeSnapshotStore.Bounds.forCells(guild,48,160));
        assertThrows(IllegalArgumentException.class,()->new NativeSnapshotStore.Bounds(
            Integer.MIN_VALUE,0,0,Integer.MAX_VALUE,1,1));
    }

    @Test void plotRestoreUsesFinalBlockAndFluidRowsOnlyAtPackedCoordinates() {
        var saved = BsonDocument.parse("{version:8,blocks:[{x:0,y:1,z:0,name:'Ground'},"
            + "{x:0,y:2,z:0,name:'Placed'},{x:0,y:3,z:0,name:'Wet'}],"
            + "fluids:[{x:0,y:1,z:0,name:'Water'},{x:0,y:3,z:0,name:'Water'}],entities:[{}]}");
        var edits = BsonDocument.parse("{blocks:[{x:0,y:2,z:0,name:'Placed'}],fluids:[{x:0,y:3,z:0,name:'Water'}]}");
        var selected = NativeSnapshotStore.restoreBlocks(saved, edits);
        assertEquals(saved.getArray("blocks").subList(1,3), selected.getArray("blocks"));
        assertEquals(saved.getArray("fluids").subList(1,2), selected.getArray("fluids"));
        assertEquals(saved.get("version"), selected.get("version"));
        assertEquals(saved.get("entities"), selected.get("entities"));
        assertEquals(3, saved.getArray("blocks").size());
        assertTrue(NativeSnapshotStore.restoreBlocks(saved, new BsonDocument()).getArray("blocks").isEmpty());
    }
    @Test void changingGroundUpdatesBothSavedImagesAndPreservesAnOverlappingPackedEdit() {
        var previous = BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Soil_Grass'},{x:1,y:0,z:0,name:'Soil_Grass'}], fluids:[]}");
        var current = BsonDocument.parse(previous.toJson().replace("Soil_Grass", "Soil_Dirt"));
        var edit = previous.getArray("blocks").get(1);
        var edits = new BsonDocument("blocks", new BsonArray(java.util.List.of(edit)));
        var image = encoded(previous);
        var saved = new RestoreBlockChanges.Images(image, image);
        var updated = RestoreBlockChanges.update(previous, current, edits, saved);
        var placed = current.clone();
        placed.getArray("blocks").set(1, edit);
        assertArrayEquals(encoded(current).bytes(), updated.baseline().bytes());
        assertArrayEquals(encoded(placed).bytes(), updated.after().bytes());
        assertEquals(current, updated.baseline().document());
        assertEquals(placed, updated.after().document());
        assertArrayEquals(encoded(previous).bytes(), image.bytes());

        var nested = previous.clone();
        nested.put("other", nested.getArray("blocks").get(0));
        var ambiguous = encoded(nested);
        assertNull(RestoreBlockChanges.update(previous, current, edits, new RestoreBlockChanges.Images(ambiguous, image)));
        var wet = current.clone();
        wet.getArray("fluids").add(BsonDocument.parse("{x:0,y:0,z:0,name:'Water',level:7}"));
        assertNull(RestoreBlockChanges.update(previous, wet, edits, saved));
    }

    private static NativeSnapshotStore.EncodedSnapshot encoded(BsonDocument prefab) {
        var envelope = new BsonDocument("prefab", prefab);
        return new NativeSnapshotStore.EncodedSnapshot(prefab, envelope.toJson().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test void preparedRestoreIsReusableOnlyForTheSameGroundAndPermittedEdits() {
        var cells = com.hexvane.eterniamod.hexplots.PlotCells.of(com.hexvane.eterniamod.hexplots.HexLattice.DEFAULT,
            java.util.List.of(new com.hexvane.eterniamod.hexplots.HexCoord(0, 0)));
        var bounds = new NativeSnapshotStore.Bounds(0, 0, 0, 1, 1, 1);
        var ground = BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Soil_Grass'}]}");
        var edits = BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Rock_Stone'}]}");
        var prepared = new NativeRelocationCoordinator.PreparedRestore(null, bounds, cells, null, ground, edits, null, null, null, java.util.Map.of(), null, null);
        assertNotNull(prepared.destinationImages(bounds, cells, ground.clone(), edits.clone()));
        assertNull(prepared.destinationImages(bounds, cells, BsonDocument.parse("{blocks:[],entities:[]}"), edits));
        assertNull(prepared.destinationImages(bounds, cells, ground, BsonDocument.parse("{blocks:[]}")));
        assertNull(prepared.destinationImages(new NativeSnapshotStore.Bounds(0, 1, 0, 1, 2, 1), cells, ground, edits));
    }
    @Test void aDrySnapshotStillRequiresValidBlockCoordinates() {
        var malformed = BsonDocument.parse("{blocks:[{x:0,z:0}]}");
        assertThrows(BsonInvalidOperationException.class, () -> NativeSnapshotStore.canonicalEmptyFluids(malformed));
    }

    @Test void anEmptyFluidWithPositiveLevelIsRejectedEvenAtACapturedBlock() {
        var malformed = BsonDocument.parse("{blocks:[{x:0,y:0,z:0}],fluids:[{x:0,y:0,z:0,name:'Empty',level:1}]}");
        assertThrows(IllegalStateException.class, () -> NativeSnapshotStore.canonicalEmptyFluids(malformed));
    }

    @Test void onlyExplicitZeroEmptyFluidsAtCapturedCellsAreCanonicalized(){
        var source=BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Rock_Stone'},{x:1,y:0,z:0,name:'Empty'}],fluids:[{x:0,y:0,z:0,name:'Empty',level:0},{x:1,y:0,z:0,name:'Water',level:7}]}");
        var canonical=NativeSnapshotStore.canonicalEmptyFluids(source);assertEquals(2,source.getArray("fluids").size());assertEquals(1,canonical.getArray("fluids").size());assertEquals("Water",canonical.getArray("fluids").get(0).asDocument().getString("name").getValue());assertEquals(canonical,NativeSnapshotStore.canonicalEmptyFluids(canonical));
        var orphan=BsonDocument.parse("{blocks:[],fluids:[{x:0,y:0,z:0,name:'Empty',level:0}]}");assertThrows(IllegalStateException.class,()->NativeSnapshotStore.canonicalEmptyFluids(orphan));
    }
}
