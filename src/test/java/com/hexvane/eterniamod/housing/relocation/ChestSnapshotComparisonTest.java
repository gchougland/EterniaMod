package com.hexvane.eterniamod.housing.relocation;

import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChestSnapshotComparisonTest {
    private static BsonDocument chest(String fields) {
        return BsonDocument.parse("{blocks:[{name:'Chest',components:{Components:{ItemContainerBlock:{"+fields+"}}}}]}");
    }

    @Test void readingAnEmptyChestDoesNotChangeItsContents() {
        var before=chest("Capacity:18");
        var after=chest("Capacity:18,ItemContainer:{Capacity:18,Items:{}}");
        var original=after.clone();
        assertEquals(before,NativeSnapshotStore.comparisonDocument(after));
        assertEquals(original,after);
        for(String fields : new String[]{
            "Capacity:18,ItemContainer:{Capacity:18,Items:{'2':{Id:'Ingredient_Bar_Gold',Quantity:7}}}",
            "Capacity:18,ItemContainer:{Capacity:12,Items:{}}",
            "Capacity:12,ItemContainer:{Capacity:12,Items:{}}",
            "Capacity:18,ItemContainer:{Capacity:18,Items:{},Extra:true}",
            "Capacity:18,ItemContainer:{Capacity:18}",
            "Capacity:18,ItemContainer:{Capacity:18,Items:[]}"})
            assertNotEquals(before,NativeSnapshotStore.comparisonDocument(chest(fields)),fields);
        assertNotEquals(chest("Capacity:18,Droplist:'Loot'"),NativeSnapshotStore.comparisonDocument(
            chest("Capacity:18,Droplist:'Loot',ItemContainer:{Capacity:18,Items:{}}")));
    }
}
