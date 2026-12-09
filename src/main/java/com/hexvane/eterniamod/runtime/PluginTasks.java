package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.task.TaskRegistry;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Timed work for the plugin. Since Update 8 plugins schedule through their own {@link TaskRegistry}, which cancels the
 * tasks when the plugin shuts down. Tasks run on the server's scheduler thread: hand world work to the world and storage
 * work to a worker, exactly as before.
 */
public final class PluginTasks {
    private PluginTasks() {}

    private static TaskRegistry registry() {
        EterniaModPlugin plugin = EterniaModPlugin.get();
        if (plugin == null) throw new IllegalStateException("Eternia is not running");
        return plugin.getTaskRegistry();
    }

    public static ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) { return registry().schedule(task, delay, unit); }

    public static ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit) {
        return registry().scheduleAtFixedRate(task, initialDelay, period, unit);
    }
}
