package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hexvane.eterniamod.runtime.WorkerPools;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Durable 48-hour deadlines come from GuildService; this worker performs and acknowledges native packing. */
public final class GuildDepartureWorker implements AutoCloseable {
    private final EterniaModPlugin plugin;
    private static final WorkerPools.Key<ScheduledExecutorService> TIMER = WorkerPools.worldTimer("eternia-guild-departures");
    private final String worker="native-departures-"+UUID.randomUUID();
    private final AtomicBoolean running=new AtomicBoolean();
    private final Consumer<Throwable> errors;
    public GuildDepartureWorker(EterniaModPlugin plugin,Consumer<Throwable> errors){this.plugin=plugin;this.errors=errors;}
    private UUID attachedPlot(Owner owner,UUID guild){
        return plugin.getServices().housing().slots(owner).stream().filter(s->guild.equals(s.attachedGuild())&&s.state()==HousingService.State.ACTIVE).map(HousingService.Slot::propertyId).findFirst().orElse(null);
    }
    private UUID operationFor(GuildService.DepartureJob job) {
        UUID operation = UUID.nameUUIDFromBytes(("guild-departure:"+job.id()).getBytes(StandardCharsets.UTF_8));
        var journal = plugin.getServices().journal();
        while (journal.find(operation).map(JournalService.Operation::state).orElse(null) == JournalService.State.CANCELLED) {
            operation = UUID.nameUUIDFromBytes(("retry:"+operation).getBytes(StandardCharsets.UTF_8));
        }
        return operation;
    }
    private ScheduledFuture<?> polling;
    public void start(){polling=TIMER.get().scheduleWithFixedDelay(this::poll,0,60,TimeUnit.SECONDS);}
    public void poll(){
        if(!running.compareAndSet(false,true))return;
        try{
            var jobs=plugin.getServices().guilds().leaseDueDepartures(worker,1);
            if(jobs.isEmpty()){running.set(false);return;}
            var job=jobs.getFirst();Owner owner=Owner.player(job.playerId());
            // The plot joined to the guild the player left (plots beside a guild are no longer made; old ones still go).
            var attached=attachedPlot(owner,job.guildId());
            var location=attached==null?null:plugin.getServices().housing().property(attached).map(HousingService.Property::location).orElse(null);
            if(location==null){plugin.getServices().guilds().acknowledgeDeparture(job.id(),worker,operationFor(job));running.set(false);return;}
            var world=Universe.get().getWorld(location.worldId());
            if(world==null){running.set(false);return;} // Lease expires; do not fabricate completion for an offline world.
            runJob(job,world,0);
        }catch(Throwable failure){running.set(false);errors.accept(failure);}
    }
    private void runJob(GuildService.DepartureJob job,com.hypixel.hytale.server.core.universe.world.World world,int attempt){
        try{
            Owner owner=Owner.player(job.playerId());var property=attachedPlot(owner,job.guildId());if(property==null){running.set(false);return;}
            var slot=plugin.getServices().housing().slot(property).orElseThrow();
            boolean occupied = NativeRelocationCoordinator.evacuate(plugin, world, slot.propertyId());
            if (NativeRelocationCoordinator.waitForEvacuation(occupied, attempt)) {
                TIMER.get().schedule(() -> runJob(job, world, attempt + 1), 1, TimeUnit.SECONDS);
                return;
            }
            UUID operation=operationFor(job);
            plugin.getRelocation().packAutomatically(world, property, operation, () -> {
                if (!property.equals(attachedPlot(owner,job.guildId()))) throw new IllegalStateException("The plot is no longer attached to this guild");
                plugin.getServices().guilds().requireDepartureLease(job.id(),worker);
            });
            plugin.getServices().guilds().acknowledgeDeparture(job.id(),worker,operation);running.set(false);
        }catch(Throwable failure){running.set(false);errors.accept(failure);}
    }
    @Override public void close(){if (polling != null) polling.cancel(false);}
}
