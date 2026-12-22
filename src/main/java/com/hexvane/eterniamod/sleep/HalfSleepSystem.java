package com.hexvane.eterniamod.sleep;

import com.hypixel.hytale.builtin.beds.sleep.components.PlayerSleep;
import com.hypixel.hytale.builtin.beds.sleep.components.PlayerSomnolence;
import com.hypixel.hytale.builtin.beds.sleep.resources.WorldSleep;
import com.hypixel.hytale.builtin.beds.sleep.resources.WorldSomnolence;
import com.hypixel.hytale.builtin.beds.sleep.systems.world.CanSleepInWorld;
import com.hypixel.hytale.builtin.beds.sleep.systems.world.StartSlumberSystem;
import com.hypixel.hytale.builtin.mounts.MountedComponent;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.system.DelayedSystem;
import com.hypixel.hytale.protocol.SoundCategory;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.modules.time.WorldTimeResource;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.SoundUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import javax.annotation.Nonnull;

/**
 * Skips the night once half the players in a world are asleep, so one player who is awake or away cannot hold up the rest.
 *
 * <p>The game's own skip stops the moment anybody is awake, so it cannot be used here. This moves the clock to morning and
 * wakes the sleepers the way the game does afterwards. Players who are up only see morning come. When everyone sleeps
 * this stays out of the way and the game plays its usual night. Reads and writes only the world being ticked.
 */
public final class HalfSleepSystem extends DelayedSystem<EntityStore> {
    private static final String COLOR = "#5AB5B5";
    private static final long NOTICE_EVERY_NANOS = 15_000_000_000L;

    /** What players in one world were last told, so getting in and out of bed cannot flood the chat. */
    private record Notice(int asleep, long at) {}

    private final Predicate<String> worlds;
    private final Map<World, Notice> notices = Collections.synchronizedMap(new WeakHashMap<>());

    /** {@code worlds} says by name where the rule counts. */
    public HalfSleepSystem(Predicate<String> worlds) { super(0.5f); this.worlds = worlds; }

    @Override
    public void delayedTick(float dt, int systemIndex, @Nonnull Store<EntityStore> store) {
        World world = store.getExternalData().getWorld();
        int players = 0, asleep = 0;
        for (PlayerRef player : world.getPlayerRefs()) {
            var ref = player.getReference();
            if (ref == null || !ref.isValid()) continue;
            players++;
            if (StartSlumberSystem.isReadyToSleep(store, ref)) asleep++;
        }
        if (asleep == 0 || asleep == players) return;
        if (!worlds.test(world.getName()) || CanSleepInWorld.check(world).isNegative()) return;
        // The game is already playing a night everyone slept through; it ends that one itself.
        if (store.getResource(WorldSomnolence.getResourceType()).getState() != WorldSleep.Awake.INSTANCE) return;
        if (SleepRule.skipsNight(asleep, players)) skipNight(world, store, asleep, players);
        else tellProgress(world, asleep, players);
    }

    private void skipNight(World world, Store<EntityStore> store, int asleep, int players) {
        var config = world.getGameplayConfig().getWorldConfig().getSleepConfig();
        var time = store.getResource(WorldTimeResource.getResourceType());
        time.setGameTime(SleepRule.morning(time.getGameTime(), config.getWakeUpHour()), world, store);
        int sound = config.getSounds().getSuccessIndex();
        store.forEachEntityParallel(PlayerSomnolence.getComponentType(), (index, chunk, buffer) -> {
            var somnolence = chunk.getComponent(index, PlayerSomnolence.getComponentType());
            if (somnolence == null || somnolence.getSleepState() instanceof PlayerSleep.FullyAwake) return;
            var ref = chunk.getReferenceTo(index);
            buffer.putComponent(ref, PlayerSomnolence.getComponentType(), PlayerSomnolence.AWAKE);
            var mounted = chunk.getComponent(index, MountedComponent.getComponentType());
            if (mounted != null && mounted.isBlockMount()) buffer.tryRemoveComponent(ref, MountedComponent.getComponentType());
            var player = chunk.getComponent(index, PlayerRef.getComponentType());
            if (player != null) SoundUtil.playSoundEvent2dToPlayer(player, sound, SoundCategory.UI);
        });
        notices.remove(world);
        tell(world, Message.translation("eterniamod_common.eterniamod.common.sleepSkipped")
            .param("asleep", asleep).param("players", players));
    }

    private void tellProgress(World world, int asleep, int players) {
        var last = notices.get(world);
        long now = System.nanoTime();
        if (last != null && now - last.at < NOTICE_EVERY_NANOS && asleep <= last.asleep) return;
        // Nothing new to say: the same players are still in bed.
        if (last != null && asleep == last.asleep && now - last.at < NOTICE_EVERY_NANOS * 4) return;
        notices.put(world, new Notice(asleep, now));
        tell(world, Message.translation("eterniamod_common.eterniamod.common.sleepProgress")
            .param("asleep", asleep).param("players", players).param("needed", SleepRule.needed(players)));
    }

    private static void tell(World world, Message message) {
        for (PlayerRef player : world.getPlayerRefs()) player.sendMessage(message.color(COLOR));
    }
}
