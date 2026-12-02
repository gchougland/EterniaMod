package com.hexvane.eterniamod.housing.relocation;
import org.bson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
final class NativeSnapshotFormatTest {
    @Test void preparedRestoreIsReusableOnlyForTheSameGroundAndPermittedEdits() {
        var cells = com.hexvane.eterniamod.hexplots.PlotCells.of(com.hexvane.eterniamod.hexplots.HexLattice.DEFAULT,
            java.util.List.of(new com.hexvane.eterniamod.hexplots.HexCoord(0, 0)));
        var bounds = new NativeSnapshotStore.Bounds(0, 0, 0, 1, 1, 1);
        var ground = BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Soil_Grass'}]}");
        var edits = BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Rock_Stone'}]}");
        var prepared = new NativeRelocationCoordinator.PreparedRestore(null, bounds, cells, ground, edits, null, null);
        assertTrue(prepared.matches(bounds, cells, ground.clone(), edits.clone()));
        assertFalse(prepared.matches(bounds, cells, BsonDocument.parse("{blocks:[{x:0,y:0,z:0,name:'Soil_Dirt'}]}"), edits));
        assertFalse(prepared.matches(bounds, cells, ground, BsonDocument.parse("{blocks:[]}")));
        assertFalse(prepared.matches(new NativeSnapshotStore.Bounds(0, 1, 0, 1, 2, 1), cells, ground, edits));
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
