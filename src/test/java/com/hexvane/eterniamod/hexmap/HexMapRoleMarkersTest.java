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
    @Test void neighboringNamedPropertiesKeepTheirLabelsInsideOneSharedOutline() {
        var lattice = HexLattice.DEFAULT;
        var owner = UUID.randomUUID();
        var a = new HexLandView.PlotInfo(UUID.randomUUID(),HexLandView.OwnerKind.PLAYER,owner,null,PlotCells.of(lattice,List.of(HexCoord.ORIGIN)));
        var east = new HexCoord(1,0);
        var b = new HexLandView.PlotInfo(UUID.randomUUID(),HexLandView.OwnerKind.PLAYER,owner,null,PlotCells.of(lattice,List.of(east)));
        var state = new HexMapOverlayService.WorldState();
        state.setView(new HexLandView("housing",lattice,Set.of(),Set.of(),Set.of(),List.of(a,b)));
        state.refreshLabels(List.of(),plot -> "Hexvane");
        assertEquals(1,state.labels.size());
        state.refreshLabels(List.of(),plot -> plot.equals(a) ? "Oak Orchard" : "Willow Farm");
        assertEquals(1,state.regions.size());
        assertEquals(2,state.labels.size());
        for (var label : state.labels) {
            var cell = label.text().equals("Oak Orchard") ? HexCoord.ORIGIN : east;
            assertEquals(label.key(),state.labelKeyAt((int)lattice.centerX(cell),(int)lattice.centerZ(cell)));
            assertNotNull(HexMapLabels.place(label,1,2,state::labelKeyAt));
        }
        state.refreshLabels(List.of(),plot -> "Hexvane");
        assertEquals(1,state.labels.size());
        assertEquals(state.labelSlots.get(HexCoord.ORIGIN),state.labelSlots.get(east));
    }

    @Test void adventureClaimsPaintForOwnersAndVisitorsThenDisappearOnAbandon() {
        var services = new com.hexvane.eterniamod.domain.EterniaServices(new com.hexvane.eterniamod.persistence.InMemoryStore());
        UUID player = UUID.randomUUID();
        var owner = com.hexvane.eterniamod.domain.Owner.player(player);
        var settings = com.hexvane.eterniamod.wildland.WildLandSettings.current();
        services.accounts().recordAuthenticatedLogin(player,"Mira");
        String world = "adventure_map_test";
        var result = services.wildLand().add(world,owner,player,HexCoord.ORIGIN,settings,c -> false);
        assertTrue(result.ok());
        com.hexvane.eterniamod.wildland.WildLandIndex.reload(services);
        var view = com.hexvane.eterniamod.wildland.WildLandIndex.mapView(world);
        var plot = view.plotAt(HexCoord.ORIGIN);
        assertEquals(player,plot.ownerId());
        var state = new HexMapOverlayService.WorldState();
        state.setView(view);
        state.refreshAdventureLabels();
        assertEquals(1,state.labels.size());
        assertTrue(state.markers.isEmpty());
        var base = HexMapPixels.pack(16,16,new int[256]);
        int x = (int)Math.floor(view.lattice().centerX(HexCoord.ORIGIN)/32);
        int z = (int)Math.floor(view.lattice().centerZ(HexCoord.ORIGIN)/32);
        var own = HexMapOverlayService.paintTile(state,base,x,z,0,HexLandView.Viewer.browsing(player,null));
        var other = HexMapOverlayService.paintTile(state,base,x,z,0,HexLandView.Viewer.browsing(UUID.randomUUID(),null));
        assertNotNull(own); assertNotNull(other);
        assertFalse(Arrays.equals(HexMapPixels.unpack(own), HexMapPixels.unpack(other)));
        assertTrue(services.wildLand().abandon(plot.plotId(),player,settings).ok());
        com.hexvane.eterniamod.wildland.WildLandIndex.reload(services);
        assertNull(com.hexvane.eterniamod.wildland.WildLandIndex.mapView(world));
    }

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
