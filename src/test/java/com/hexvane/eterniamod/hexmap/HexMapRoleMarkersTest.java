package com.hexvane.eterniamod.hexmap;

import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.production.PlotRoles;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HexMapRoleMarkersTest {
    @Test void twoCottagesAndANorthernProductionCellShareOneOutline() throws Exception {
        var lattice = HexLattice.DEFAULT;
        var right = HexCoord.ORIGIN;
        var left = new HexCoord(-1, 0);
        var top = new HexCoord(0, -1);
        UUID owner = UUID.randomUUID();
        var initial = PlotCells.of(lattice, List.of(right));
        var expanded = initial.with(top);
        var saved = PlotRoles.resolve(initial, "", Set.of(), null);
        var finalRoles = PlotRoles.resolve(expanded, saved.text(), Set.of(), Map.of(top, PlotRoles.Role.PRODUCTION));
        var rightPlot = new HexLandView.PlotInfo(UUID.randomUUID(), HexLandView.OwnerKind.PLAYER, owner, null, initial);
        var leftPlot = new HexLandView.PlotInfo(UUID.randomUUID(), HexLandView.OwnerKind.PLAYER, owner, null, PlotCells.of(lattice, List.of(left)));
        var expandedPlot = new HexLandView.PlotInfo(rightPlot.plotId(), rightPlot.ownerKind(), owner, null, expanded);
        var state = new HexMapOverlayService.WorldState();
        HexLand.rememberNames(Map.of(owner,"Hexvane"));
        for (var claims : List.of(List.of(rightPlot), List.of(rightPlot,leftPlot), List.of(expandedPlot,leftPlot))) {
            state.setView(new HexLandView("hub",lattice,Set.of(),Set.of(),Set.of(),claims));
            state.refreshRoles(id -> id.equals(rightPlot.plotId()) && claims.contains(expandedPlot) ? finalRoles.text() : "");
            state.refreshLabels(List.of());
            assertEquals(1, state.labels.size());
        }
        assertEquals(state.slots.get(right), state.slots.get(left));
        assertEquals(state.slots.get(right), state.slots.get(top));
        assertEquals(Map.of(right,PlotRoles.Role.HOUSE,left,PlotRoles.Role.HOUSE,top,PlotRoles.Role.PRODUCTION),state.markers);
        int size = 64;
        var image = new BufferedImage(size*4,size*4,BufferedImage.TYPE_INT_RGB);
        int[] ground = new int[size*size];
        Arrays.fill(ground,0x536943FF);
        var base = HexMapPixels.pack(size,size,ground);
        Set<HexCoord> houses = new HashSet<>(), production = new HashSet<>();
        for (int z=-2;z<2;z++) for (int x=-2;x<2;x++) {
            var tile = HexMapOverlayService.paintTile(state,base,x,z,0,HexLandView.Viewer.browsing(owner,null));
            var pixels = tile == null ? ground : HexMapPixels.unpack(tile);
            for(int i=0;i<pixels.length;i++) {
                var cell=lattice.cellAt(x*32+i%size/2,z*32+i/size/2);
                if(pixels[i]==0xFFF3DAFF) houses.add(cell);
                if(pixels[i]==0xFFD27AFF) production.add(cell);
                image.setRGB((x+2)*size+i%size,(z+2)*size+i/size,pixels[i]>>>8);
            }
        }
        assertEquals(Set.of(left,right),houses);
        assertEquals(Set.of(top),production);
        Path dir=Files.createDirectories(Path.of("build","hex-labels"));
        ImageIO.write(image,"png",dir.resolve("cottage-production.png").toFile());
    }
}
