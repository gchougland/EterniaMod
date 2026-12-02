package com.hexvane.eterniamod.town;

import com.google.gson.JsonParser;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Objects;
import org.joml.Vector3i;

/** Rehearse the filler house lots through the same native paste path as the town builder. */
public final class NativeTownHousesSmoke {
    private NativeTownHousesSmoke() {}
    public static void run(EterniaModPlugin plugin,World world) throws Exception {
        if (!"1".equals(System.getenv("ETERNIA_NATIVE_SMOKE")) || !plugin.getRuntimeConfig().local()
                || plugin.getRuntimeConfig().postgres() || !"eternia_smoke".equals(world.getName()))
            throw new IllegalStateException("Town house test requires the isolated native fixture");
        var plan=TownPlan.load();
        var manifest=new TownBuilder.Manifest();
        var paths=new HashSet<String>();
        int lots=0;
        for(var lot:plan.lots) {
            if(!lot.prefab.contains("/Eternia_House_")) continue;
            var origin=new Vector3i(lot.at[0],8,lot.at[1]);
            try(var in=Objects.requireNonNull(NativeTownHousesSmoke.class.getResourceAsStream(
                    "/Server/Prefabs/"+lot.prefab+".prefab.json"),lot.prefab)) {
                var doc=JsonParser.parseReader(new InputStreamReader(in,StandardCharsets.UTF_8)).getAsJsonObject();
                var blocks=doc.getAsJsonArray("blocks");
                var floor=blocks.asList().stream().map(e->e.getAsJsonObject()).filter(b->b.get("y").getAsInt()==0
                    && b.get("name").getAsString().startsWith("Rock_") && !b.has("filler")).findFirst().orElseThrow();
                int oldEntities=manifest.entities.size();
                TownBuilder.paste(world,lot.prefab,origin,manifest);
                if(manifest.entities.size()-oldEntities!=doc.getAsJsonArray("entities").size())
                    throw new IllegalStateException("Missing furnishings in "+lot.prefab);
                TownBuilder.on(world,()->{
                    var actual=ChunkSectionBlockUtil.blockType(world,origin.x+floor.get("x").getAsInt(),origin.y,origin.z+floor.get("z").getAsInt());
                    if(actual==null || !floor.get("name").getAsString().equals(actual.getId()))
                        throw new IllegalStateException("House floor did not paste at its lot in "+lot.prefab);
                }).join();
            }
            paths.add(lot.prefab); lots++;
        }
        if(lots<=paths.size() || paths.isEmpty() || manifest.entities.isEmpty()
                || new HashSet<>(manifest.entities).size()!=manifest.entities.size())
            throw new IllegalStateException("Repeated town house pastes need independent furnishings");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_TOWN_HOUSES_PASS lots=%d variants=%d independentEntities=%d",
            lots,paths.size(),manifest.entities.size());
    }
}
