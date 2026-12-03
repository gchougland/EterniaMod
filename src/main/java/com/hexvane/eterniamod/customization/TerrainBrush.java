package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonString;

/** A one block stamp on flat ground. Keep the original surface material on top. */
final class TerrainBrush {
    private TerrainBrush() {}

    static BsonDocument shape(BsonDocument current,int width,boolean raise) {
        if(!current.getArray("fluids",new org.bson.BsonArray()).isEmpty()) throw new IllegalStateException("Choose dry ground.");
        var result=current.clone();
        var cells=CellEdits.index(result,"blocks");
        for(int x=0;x<width;x++) for(int z=0;z<width;z++){
            var below=cells.get(x+",0,"+z);
            var surface=cells.get(x+",1,"+z);
            var above=cells.get(x+",2,"+z);
            var headroom=cells.get(x+",3,"+z);
            if(!soil(below)||!soil(surface)||!air(above)||!air(headroom))
                throw new IllegalStateException("Choose flat, clear soil with solid ground underneath.");
            var surfaceName=surface.getString("name");
            if(raise){
                above.put("name",surfaceName);
                surface.put("name",below.getString("name"));
            }else{
                below.put("name",surfaceName);
                surface.put("name",new BsonString("Empty"));
            }
        }
        return result;
    }

    private static boolean plain(BsonDocument cell){
        return cell!=null && !cell.containsKey("components") && cell.getInt32("filler",new BsonInt32(0)).getValue()==0;
    }

    private static boolean soil(BsonDocument cell){
        if(!plain(cell)) return false;
        String id=cell.getString("name").getValue();
        return (id.startsWith("Soil_")||id.startsWith("Grass_")||id.startsWith("Sand_"))
            && TerraformBlocks.isGround(id) && !TerraformBlocks.isTilled(id);
    }

    private static boolean air(BsonDocument cell){
        return plain(cell) && cell.getString("name").getValue().equals("Empty");
    }
}
