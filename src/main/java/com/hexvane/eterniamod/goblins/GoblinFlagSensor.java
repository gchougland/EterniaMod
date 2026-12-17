package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.builtin.gameflags.integration.npc.builders.BuilderSensorGameFlag;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.asset.builder.validators.IntValidator;
import com.hypixel.hytale.server.npc.asset.builder.validators.RelationalOperator;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.instructions.Sensor;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;

/** Vanilla's GameFlag NPC sensor, reading the temple host's own steps inside a temple copy. */
public final class GoblinFlagSensor extends SensorBase {
    public static final String TYPE="EterniaGameFlag";
    private final String flag;private final int level;private final RelationalOperator comparator;

    GoblinFlagSensor(Builder builder,BuilderSupport support) {
        super(builder);flag=builder.getFlag(support);level=builder.getLevel(support);comparator=builder.getComparator(support);
    }
    @Override public boolean matches(Ref<EntityStore> ref,ExecutionSupport support,double dt,Store<EntityStore> store) {
        var world=store.getExternalData().getWorld();
        return super.matches(ref,support,dt,store)&&GoblinCampaign.ready(world)&&IntValidator.compare(GoblinCampaign.level(world,flag),comparator,level);
    }
    @Override public InfoProvider getSensorInfo(){return null;}

    public static final class Builder extends BuilderSensorGameFlag {
        @Override public String getLongDescription(){return "Test a goblin campaign step against a level, for the temple host inside a temple copy";}
        @Override public Sensor build(BuilderSupport support){return new GoblinFlagSensor(this,support);}
    }
}
