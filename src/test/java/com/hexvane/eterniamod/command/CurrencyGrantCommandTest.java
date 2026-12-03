package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.domain.CurrencyGrantService;
import com.hexvane.eterniamod.socialui.CommandCatalog;
import com.hypixel.hytale.server.core.command.system.CommandManager;
import com.hypixel.hytale.server.core.permissions.PermissionQuery;
import com.hypixel.hytale.server.core.permissions.provider.HytalePermissionsProvider;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import java.lang.reflect.Proxy;
import java.util.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CurrencyGrantCommandTest {
    @Test void playerAndStaffCommandsUseTheExpectedPermissions(@TempDir Path temp)throws Exception {
        // Native command classes require Hytale's JUL manager from JVM startup. Keep it isolated
        // from the domain/JDBC suite's ordinary logging configuration.
        String cp=String.join(java.io.File.pathSeparator,
            Path.of(CurrencyGrantCommandTest.class.getResource("/manifest.json").toURI())
                .getParent().toString(),
            Path.of(CurrencyGrantCommandTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            Path.of(CurrencyGrantCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            Path.of(AbstractCommandCollection.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        Path log=temp.resolve("commands.log"),failure=temp.resolve("failure.txt");
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),
            "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager","-cp",cp,Probe.class.getName(),failure.toString())
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(20,TimeUnit.SECONDS),"Native command test timed out");
            assertEquals(0,process.exitValue(),Files.exists(failure)?Files.readString(failure):Files.readString(log));
        } finally {if(process.isAlive())process.destroyForcibly();}
    }
    public static final class Probe {
    public static void main(String[] args) {
        try {checkCommands();}catch(Throwable failure){
            var text=new java.io.StringWriter();failure.printStackTrace(new java.io.PrintWriter(text));
            try{Files.writeString(Path.of(args[0]),text.toString());}catch(Exception ignored){}
            System.exit(1);
        }
    }
    private static void checkCommands() {
        checkAdventurerCommands();
        var parent=new AbstractCommandCollection("admin","Admin") {{setPermissionGroups("hytale:WorldEditor");}};
        for(var currency:CurrencyGrantService.Currency.values()) {
            var command=new CurrencyGrantCommand(currency);parent.addSubCommand(command);
            check(CurrencyGrantCommand.PERMISSION.equals(command.getPermission()),"Explicit permission missing");
            check(command.getPermissionGroups().isEmpty(),"Builder permission inheritance");
            check(!command.hasPermission(sender(false)),"Unauthorized sender allowed");
            check(command.hasPermission(sender(true)),"Authorized sender rejected");
        }
        var prize=new BossPrizeCommand();parent.addSubCommand(prize);
        check(CurrencyGrantCommand.PERMISSION.equals(prize.getPermission()),"Boss prize needs explicit currency authority");
        check(prize.getPermissionGroups().isEmpty() && !prize.hasPermission(sender(false)) && prize.hasPermission(sender(true)),
            "Boss prize permissions differ from currency grants");
        var groups=new HashMap<String,Set<String>>();parent.putRecursivePermissionGroups(groups);
        check(groups.values().stream().noneMatch(permissions->permissions.contains(CurrencyGrantCommand.PERMISSION)),"Currency permission granted to a default group");
    }
    private static void checkAdventurerCommands() {
        var manager = new CommandManager();
        var root = new EterniaModCommand();
        manager.registerSystemCommand(root);
        manager.registerSystemCommand(new EterniaHubCommand());
        manager.registerSystemCommand(new EterniaHomeCommand());
        manager.registerSystemCommand(new com.hypixel.hytale.builtin.mounts.commands.MountCommand());
        manager.registerSystemCommand(new EterniaMountCommand());
        var whisper = new WhisperCommand();
        manager.registerSystemCommand(whisper);
        for (var command : TeleportRequestCommands.all()) manager.registerSystemCommand(command);
        var grants = manager.createVirtualPermissionGroups().get(HytalePermissionsProvider.DEFAULT_GROUP);
        CommandSender player = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
            new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
                if (method.getName().equals("hasPermission"))
                    return grants.contains(args[0] instanceof PermissionQuery query ? query.getId() : args[0]);
                throw new UnsupportedOperationException(method.getName());
            });
        for (var entry : CommandCatalog.ENTRIES)
            check(CommandCatalog.permitted(player, entry), "Default player cannot use " + entry.typed());
        check(whisper.hasPermission(player) && whisper.getAliases().equals(Set.of("whisper")), "Whisper access or aliases changed");
        var bulkPack = root.getSubCommand("admin").getSubCommand("packplots");
        check("eternia.admin.packplots".equals(bulkPack.getPermission()) && !bulkPack.hasPermission(player),
            "World packing must require explicit administrator permission");
        checkWhisperRules();
        for (String name : List.of("guildchat", "party", "land", "chat"))
            check(root.getSubCommand(name).hasPermission(player), "Default player cannot use /e " + name);
        for (String name : List.of("decline", "kick", "promote", "disband"))
            check(root.getSubCommand("party").getSubCommand(name).hasPermission(player), "Missing /e party " + name);
        for (String name : List.of("guild", "friends", "unfriend"))
            check(root.getSubCommand("land").getSubCommand(name).hasPermission(player), "Missing /e land " + name);
        for (String name : List.of("admin", "mod", "build", "rank", "playground", "plots", "season", "prefab", "prop", "building"))
            check(!root.getSubCommand(name).hasPermission(player), "Default player can use staff command /e " + name);
    }
    private static void checkWhisperRules() {
        var services = new com.hexvane.eterniamod.domain.EterniaServices(new com.hexvane.eterniamod.persistence.InMemoryStore(),
            java.time.Clock.systemUTC(), UUID::randomUUID);
        UUID from = UUID.randomUUID(), to = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(from, "Rowan");
        services.accounts().recordAuthenticatedLogin(to, "Mira");
        check(WhisperCommand.blockReason(services, from, to).isEmpty(), "Allowed whisper rejected");
        services.friends().block(to, from);
        check(WhisperCommand.blockReason(services, from, to).isPresent(), "Recipient's block ignored");
        check(WhisperCommand.blockReason(services, to, from).isPresent(), "Sender's block ignored");
        services.friends().unblock(to, from);
        check(WhisperCommand.blockReason(services, from, to).isEmpty(), "Unblocking did not restore whispers");
        com.hexvane.eterniamod.chat.ChatGate.install(id -> Optional.of(com.hypixel.hytale.server.core.Message.raw("Muted")));
        try {
            check(WhisperCommand.blockReason(services, from, to).isPresent(), "Muted sender can whisper");
        } finally {
            com.hexvane.eterniamod.chat.ChatGate.install(null);
        }
    }
    private static void check(boolean pass,String message){if(!pass)throw new AssertionError(message);}
    private static CommandSender sender(boolean allowed) {
        return (CommandSender)Proxy.newProxyInstance(CommandSender.class.getClassLoader(),new Class<?>[]{CommandSender.class},(proxy,method,args)->{
            if(method.getName().equals("hasPermission"))return allowed&&CurrencyGrantCommand.PERMISSION.equals(args[0] instanceof com.hypixel.hytale.server.core.permissions.PermissionQuery query?query.getId():args[0]);
            if(method.getName().equals("getUuid"))return new UUID(0,1);
            if(method.getName().equals("getUsername"))return "Tester";
            throw new UnsupportedOperationException(method.getName());
        });
    }
    }
}
