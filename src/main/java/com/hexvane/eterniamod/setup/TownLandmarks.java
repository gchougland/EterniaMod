package com.hexvane.eterniamod.setup;

import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.town.TownPlan;
import java.util.ArrayList;
import java.util.List;

/** Public destinations in an authored town, relative to its registered plaza's northwest corner. */
final class TownLandmarks {
    record Place(String name, String icon, int x, int z) {}
    final List<Place> places;
    private final int width;
    private final int depth;

    TownLandmarks(TownPlan plan) {
        int x = plan.plaza.min[0], z = plan.plaza.min[1];
        width = plan.plaza.max[0] - x + 1;
        depth = plan.plaza.max[1] - z + 1;
        var result = new ArrayList<Place>();
        for (var piece : plan.pad.pieces) {
            String name = name(piece);
            result.add(new Place(name, "Home.png", piece.at[0] - x, piece.at[1] - z));
        }
        for (var piece : plan.lots) {
            String name = name(piece);
            if (name.startsWith("House Shop")) name = "Shop";
            else if (name.startsWith("House ")) continue;
            result.add(new Place(name, "Home.png", piece.front[0] - x, piece.front[1] - z));
        }
        for (var piece : plan.features) {
            String name = name(piece);
            if (name.equals("Fountain") || name.equals("Well"))
                result.add(new Place(name, "Coordinate.png", piece.at[0] - x, piece.at[1] - z));
            else if (name.startsWith("Stall "))
                result.add(new Place("Market Stall", "Eternia_Shop.png", piece.at[0] - x, piece.at[1] - z));
        }
        for (var gate : plan.walls.gates)
            result.add(new Place(Character.toUpperCase(gate.side.charAt(0)) + gate.side.substring(1) + " Gate",
                "Temple_Gateway.png", gate.origin[0] - x, gate.origin[1] - z));
        places = List.copyOf(result);
    }

    boolean matches(PlotRect plaza) { return plaza.width() == width && plaza.depth() == depth; }

    private static String name(TownPlan.Piece piece) {
        return piece.prefab.substring(piece.prefab.lastIndexOf('/') + 1).replaceFirst("^Eternia_", "")
            .replaceFirst("_T[1-3]$", "").replace('_', ' ');
    }
}
