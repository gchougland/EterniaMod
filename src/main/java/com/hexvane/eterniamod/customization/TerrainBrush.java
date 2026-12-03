package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonString;

/** A one block stamp on flat ground. Keep the original surface material on top. */
final class TerrainBrush {
    private TerrainBrush() {}

    static BsonDocument shape(BsonDocument current,int width,boolean raise) {
        return shape(current,width,width,raise,null,java.util.Set.of());
    }

    static BsonDocument shape(BsonDocument current,int width,int depth,boolean raise,String material,java.util.Set<String> pathBlocks) {
        if(!current.getArray("fluids",new org.bson.BsonArray()).isEmpty()) throw new IllegalStateException("Choose dry ground.");
        var result=current.clone();
        var cells=CellEdits.index(result,"blocks");
        for(int x=0;x<width;x++) for(int z=0;z<depth;z++){
            var below=cells.get(x+",0,"+z);
            var surface=cells.get(x+",1,"+z);
            var above=cells.get(x+",2,"+z);
            var headroom=cells.get(x+",3,"+z);
            boolean grass = plain(above) && TerraformBlocks.isKeptGrass(above.getString("name").getValue());
            boolean painted = plain(surface) && pathBlocks.contains(surface.getString("name").getValue());
            if((!soil(surface) && !painted) || (!air(above) && !grass) || (material==null && (!soil(below) || !air(headroom))))
                throw new IllegalStateException("Choose flat, clear soil with solid ground underneath.");
            var surfaceName=surface.getString("name");
            if(grass) above.put("name",new BsonString("Empty"));
            if(material!=null){
                surface.put("name",new BsonString(material));
            }else if(raise){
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
        return !id.startsWith("Ore_") && TerraformBlocks.isGround(id) && !TerraformBlocks.isTilled(id);
    }

    private static boolean air(BsonDocument cell){
        return plain(cell) && cell.getString("name").getValue().equals("Empty");
    }
}
