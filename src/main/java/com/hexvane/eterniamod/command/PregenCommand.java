package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.runtime.ChunkPregen;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.OptionalArg;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import com.hypixel.hytale.server.core.command.system.basecommands.CommandBase;
import com.hypixel.hytale.server.core.universe.Universe;

/** /e admin pregen start|status|stop: generate a square of land ahead of players. */
final class PregenCommand extends AbstractCommandCollection {
    PregenCommand() {
        super("pregen", "Generate land in a world ahead of time");
        setPermissionGroups("hytale:WorldEditor");
        addSubCommand(new Start());
        addSubCommand(new StatusCommand());
        addSubCommand(new Stop());
    }

    private static final class Start extends CommandBase {
        private final RequiredArg<String> world = withRequiredArg("world", "World name", ArgTypes.STRING);
        private final RequiredArg<Integer> radius = withRequiredArg("radius", "Blocks out from the centre in every direction", ArgTypes.INTEGER);
        private final OptionalArg<Integer> x = withOptionalArg("x", "Centre X block (default 0)", ArgTypes.INTEGER);
        private final OptionalArg<Integer> z = withOptionalArg("z", "Centre Z block (default 0)", ArgTypes.INTEGER);
        private final OptionalArg<Integer> parallel = withOptionalArg("parallel", "Columns loading at once (default 8)", ArgTypes.INTEGER);
        Start() { super("start", "Start generating a square around a point"); setPermissionGroups("hytale:WorldEditor"); }
        @Override protected void executeSync(CommandContext context) {
            var target = Universe.get().getWorld(world.get(context));
            if (target == null) { context.sendMessage(Message.raw("No loaded world is called " + world.get(context) + ".")); return; }
            int blocks = radius.get(context), width = parallel.provided(context) ? parallel.get(context) : 8;
            if (blocks < 32 || blocks > 30000) { context.sendMessage(Message.raw("Choose a radius from 32 to 30000 blocks.")); return; }
            if (width < 1 || width > 64) { context.sendMessage(Message.raw("Choose from 1 to 64 columns at once.")); return; }
            int cx = Math.floorDiv(x.provided(context) ? x.get(context) : 0, 32), cz = Math.floorDiv(z.provided(context) ? z.get(context) : 0, 32);
            var area = new ChunkPregen.Area(target.getName(), cx, cz, Math.ceilDiv(blocks, 32));
            try {
                ChunkPregen.start(EterniaModPlugin.get(), area, width);
                context.sendMessage(Message.raw("Generating " + area.total() + " columns in " + target.getName() + " around chunk "
                    + cx + ", " + cz + ". Progress goes to the server log every 30 seconds; use /e admin pregen status."));
            } catch (IllegalStateException busy) {
                context.sendMessage(Message.raw(busy.getMessage()));
            }
        }
    }

    private static final class StatusCommand extends CommandBase {
        StatusCommand() { super("status", "Show pregen progress"); setPermissionGroups("hytale:WorldEditor"); }
        @Override protected void executeSync(CommandContext context) {
            var s = ChunkPregen.status();
            if (s == null) { context.sendMessage(Message.raw("No pregen has run since the server started.")); return; }
            long left = s.area().total() - s.done();
            context.sendMessage(Message.raw(String.format("%s %s: %d of %d columns (%.1f%%), %.1f a second, %d failed, %d loading%s%s",
                s.running() ? "Running" : "Stopped", s.area().world(), s.done(), s.area().total(), 100.0 * s.done() / s.area().total(),
                s.perSecond(), s.failed(), s.inFlight(), s.paused() ? ", paused while memory is busy" : "",
                s.running() && s.perSecond() > 0 ? ", about " + ChunkPregen.formatSeconds((long) (left / s.perSecond())) + " left" : "")));
        }
    }

    private static final class Stop extends CommandBase {
        private final OptionalArg<String> forget = withOptionalArg("forget", "Type forget to also drop saved progress", ArgTypes.STRING);
        Stop() { super("stop", "Pause the pregen; it keeps its place unless you add forget"); setPermissionGroups("hytale:WorldEditor"); }
        @Override protected void executeSync(CommandContext context) {
            boolean drop = forget.provided(context) && "forget".equalsIgnoreCase(forget.get(context));
            boolean was = ChunkPregen.stop(EterniaModPlugin.get(), drop);
            context.sendMessage(Message.raw(drop ? "Pregen stopped and its progress was dropped."
                : was ? "Pregen stopped. It continues where it left off after a restart, or start it again to begin from the centre." : "No pregen is running."));
        }
    }
}
