package com.hexvane.eterniamod.portals;

import com.hypixel.hytale.server.core.asset.type.environment.config.Environment;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.EnvironmentSection;
import java.util.Set;
import org.joml.Vector3i;

/** Which shipped land picture suits a pad, from the environment it stands in. */
final class PortalLand {
    static final String PLAIN = "plains";
    static final Set<String> ALL = Set.of(PLAIN, "forest", "desert", "autumn", "snow", "mountain", "coast", "river");

    private PortalLand() {}

    /** World thread. Empty while the land is not loaded. */
    static String at(World world, Vector3i p) {
        var ref = world.getChunkStore().getChunkSectionReferenceAtBlock(p.x, p.y, p.z);
        var section = ref == null || !ref.isValid() ? null : world.getChunkStore().getStore().getComponent(ref, EnvironmentSection.getComponentType());
        var environment = section == null ? null : Environment.getAssetMap().getAsset(section.get(p.x, p.y, p.z));
        return environment == null ? "" : of(environment.getId());
    }

    static String of(String environment) {
        if (environment.contains("Shore")) return "coast";
        if (environment.contains("Mountain") || environment.contains("Plateau") || environment.contains("Mineshaft")) return "mountain";
        if (environment.contains("Autumn")) return "autumn";
        if (environment.contains("Swamp") || environment.contains("Oasis")) return "river";
        if (environment.contains("Zone3") || environment.contains("Cold")) return "snow";
        if (environment.contains("Zone2") || environment.contains("Warm")) return "desert";
        if (environment.contains("Forest") || environment.contains("Jungle") || environment.contains("Kweebec") || environment.contains("Azure")) return "forest";
        return PLAIN;
    }

    static String picture(String land, boolean big) { return "EterniaMod/Teleporters/" + (ALL.contains(land) ? land : PLAIN) + (big ? "Big" : "") + ".png"; }
}
