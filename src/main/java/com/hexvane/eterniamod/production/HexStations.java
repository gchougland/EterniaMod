package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.placement.HexPlacement;
import java.util.ArrayList;
import java.util.List;

/** Which stations stand on which hexagon of a plot. */
public final class HexStations {
    private HexStations() {}

    /** The stations standing on {@code cell}. World thread. */
    public static List<HubPlotProp> on(EterniaModPlugin plugin, HubPlotRecord plot, HexCoord cell) {
        var out = new ArrayList<HubPlotProp>();
        for (HubPlotProp prop : plot.getProps()) {
            var def = plugin.getPropCatalog().get(prop.getPropId());
            if (def != null && HexPlacement.isGenerator(def) && cell.equals(HexPlacement.standingCell(plot.getCells().lattice(), prop, def))) out.add(prop);
        }
        return out;
    }
}
