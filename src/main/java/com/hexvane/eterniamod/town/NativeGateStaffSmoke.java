package com.hexvane.eterniamod.town;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.setup.ManagedHubServices;
import com.hypixel.hytale.server.core.permissions.HytalePermissions;
import com.hypixel.hytale.server.core.permissions.PermissionsModule;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.Set;
import java.util.UUID;
import org.joml.Vector3i;

public final class NativeGateStaffSmoke {
    private NativeGateStaffSmoke() {}
    public static void run(EterniaModPlugin plugin, World world) throws Exception {
        if (!"1".equals(System.getenv("ETERNIA_NATIVE_SMOKE")) || !plugin.getRuntimeConfig().local()
                || plugin.getRuntimeConfig().postgres() || !"eternia_smoke".equals(world.getName()))
            throw new IllegalStateException("Gate staff test requires the isolated native fixture");
        var plan=TownPlan.load();
        var terrain=TownTerrainPlanner.plan(plan,(x,z)->32+Math.floorDiv(z,8));
        var gate=plan.walls.gates.stream().filter(g->g.side.equals("south")).findFirst().orElseThrow();
        var m=new TownBuilder.Manifest();
        m.anchor=new int[]{32,terrain.anchorY(),-72};
        var at=new Vector3i(m.anchor[0]+gate.origin[0],terrain.gateBase[plan.walls.gates.indexOf(gate)]+1,m.anchor[2]+gate.origin[1]);
        TownBuilder.loadArea(world,at.x-16,at.z-12,at.x+16,at.z+12);
        TownBuilder.paste(world,gate.prefab,at,m);
        var actor=UUID.randomUUID();
        var permission=Set.of(HytalePermissions.BUILDER_TOOLS_EDITOR.getId());
        PermissionsModule.get().addUserPermission(actor,permission);
        try {
            TownBuilder.on(world,()->{
                TownBuilder.register(plugin,world,plan,m);
                TownBuilder.staffGate(plugin,world,actor,m,terrain.gateStaff());
                TownBuilder.staffGate(plugin,world,actor,m,terrain.gateStaff());
                if(m.services.size()!=2) throw new IllegalStateException("Expected two new gate staff after repeat setup");
                for(var spot:terrain.gateStaff()){
                    var position=ManagedHubServices.standing(world,spot.role().role()).orElseThrow();
                    if(position.x()!=m.anchor[0]+spot.x()+0.5 || position.y()!=at.y || position.z()!=m.anchor[2]+spot.z()+0.5)
                        throw new IllegalStateException("Gate staff at incorrect position");
                }
                for(var id:m.services) ManagedHubServices.removeById(plugin,world,actor,UUID.fromString(id));
                for(var spot:terrain.gateStaff()) if(ManagedHubServices.live(world,spot.role().role()).isPresent())
                    throw new IllegalStateException("Gate staff survived removal");
            }).join();
        } finally { PermissionsModule.get().removeUserPermission(actor,permission); }
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_GATE_STAFF_PASS: both roles placed on the gate floor, repeat setup and removal verified");
    }
}
