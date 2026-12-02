package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import java.util.concurrent.CompletableFuture;

final class BossPrizeCommand extends AbstractAsyncCommand {
    private final RequiredArg<String> action=withRequiredArg("action","preview or award",ArgTypes.STRING);
    private final RequiredArg<String> boss=withRequiredArg("boss","Boss ID",ArgTypes.STRING);
    private final RequiredArg<String> difficulty=withRequiredArg("difficulty","Difficulty ID",ArgTypes.STRING);
    private final RequiredArg<Integer> crowns=withRequiredArg("crowns","Crown prize amount",ArgTypes.INTEGER);
    BossPrizeCommand() {
        super("bossprize","Preview or award Crowns for a recorded first boss victory");
        setPermissionGroups();
        requirePermission(CurrencyGrantCommand.PERMISSION);
    }
    @Override protected CompletableFuture<Void> executeAsync(CommandContext ctx) {
        String mode=action.get(ctx), id=boss.get(ctx), tier=difficulty.get(ctx);
        int amount=crowns.get(ctx);
        if(!mode.equals("preview") && !mode.equals("award")) {
            ctx.sendMessage(Message.raw("Choose preview or award."));
            return CompletableFuture.completedFuture(null);
        }
        var plugin=EterniaModPlugin.get();
        var services=plugin.getServices();
        String actor=String.valueOf(ctx.sender().getUuid());
        return SocialUiBootstrap.supply(services,()->{
            if(!hasPermission(ctx.sender())) {ctx.sendMessage(Message.raw("You need permission to grant currency."));return (Void)null;}
            var prize=services.currencyGrants().firstBossPrize(actor,id,tier,amount,mode.equals("award"));
            String result=switch(prize.state()) {
                case PREVIEW -> "Preview only. No Crowns awarded.";
                case AWARDED -> "Prize awarded.";
                case ALREADY_AWARDED -> "This prize was already awarded.";
            };
            ctx.sendMessage(Message.raw(result+" "+amount+" Crowns for "+(prize.winner().isBlank()?prize.player():prize.winner())
                +". First victory in "+prize.world()+" at "+prize.wonAt()+"."));
            return (Void)null;
        }).exceptionally(error->{
            Throwable cause=error;while(cause instanceof java.util.concurrent.CompletionException && cause.getCause()!=null) cause=cause.getCause();
            if(cause instanceof DomainException d && d.code()!=DomainException.Code.STORAGE_UNAVAILABLE) ctx.sendMessage(Message.raw(d.getMessage()));
            else {
                plugin.getLogger().atWarning().withCause(error).log("Could not confirm first boss prize for %s %s",id,tier);
                ctx.sendMessage(Message.raw("Could not confirm the prize. Retry with the same boss, difficulty and amount."));
            }
            return null;
        });
    }
}
