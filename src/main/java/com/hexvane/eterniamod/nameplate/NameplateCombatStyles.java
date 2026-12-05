package com.hexvane.eterniamod.nameplate;

import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.RefChangeSystem;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.modules.entityui.UIComponentList;
import com.hypixel.hytale.server.core.modules.entityui.asset.EntityUIComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;

/** Living entities normally inherit every registered combat text style, including our private nameplate styles. */
final class NameplateCombatStyles extends RefChangeSystem<EntityStore, UIComponentList> {
    @Override public ComponentType<EntityStore, UIComponentList> componentType() { return UIComponentList.getComponentType(); }
    @Override public Query<EntityStore> getQuery() { return componentType(); }

    @Override public void onComponentAdded(Ref<EntityStore> ref, UIComponentList list, Store<EntityStore> store, CommandBuffer<EntityStore> commands) {
        filter(ref, list, commands);
    }

    private static void filter(Ref<EntityStore> ref, UIComponentList list, CommandBuffer<EntityStore> commands) {
        var model = commands.getComponent(ref, ModelComponent.getComponentType());
        if (model != null) {
            var id = model.getModel().getModelAssetId();
            if (NameplateRuntime.ANCHOR_MODEL.equals(id) || NameplateRuntime.FOUNDER_MODEL.equals(id)) return;
        }
        var styles = EntityUIComponent.getAssetMap();
        var keep = new ArrayList<String>();
        boolean found = false;
        for (int id : list.getComponentIds()) {
            var style = styles.getAsset(id);
            if (style == null) continue;
            if (style.getId().startsWith("Eternia_Nameplate_")) found = true;
            else keep.add(style.getId());
        }
        if (found) commands.putComponent(ref, UIComponentList.getComponentType(), new UIComponentList(keep.toArray(String[]::new)));
    }

    @Override public void onComponentSet(Ref<EntityStore> ref, UIComponentList previous, UIComponentList list, Store<EntityStore> store, CommandBuffer<EntityStore> commands) {
        onComponentAdded(ref, list, store, commands);
    }

    @Override public void onComponentRemoved(Ref<EntityStore> ref, UIComponentList list, Store<EntityStore> store, CommandBuffer<EntityStore> commands) {}

    static final class Spawn extends RefSystem<EntityStore> {
        @Override public Query<EntityStore> getQuery() { return UIComponentList.getComponentType(); }
        @Override public void onEntityAdded(Ref<EntityStore> ref, AddReason reason, Store<EntityStore> store, CommandBuffer<EntityStore> commands) {
            filter(ref, commands.getComponent(ref, UIComponentList.getComponentType()), commands);
        }
        @Override public void onEntityRemove(Ref<EntityStore> ref, RemoveReason reason, Store<EntityStore> store, CommandBuffer<EntityStore> commands) {}
    }
}
