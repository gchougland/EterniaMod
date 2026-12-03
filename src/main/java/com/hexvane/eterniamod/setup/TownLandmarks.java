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
        places = List.copyOf(result);
    }

    boolean matches(PlotRect plaza) { return plaza.width() == width && plaza.depth() == depth; }

    private static String name(TownPlan.Piece piece) {
        return piece.prefab.substring(piece.prefab.lastIndexOf('/') + 1).replaceFirst("^Eternia_", "")
            .replaceFirst("_T[1-3]$", "").replace('_', ' ');
    }
}
