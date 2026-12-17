package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.*;
import java.nio.file.Path;
import java.util.UUID;

public final class EterniaRuntime implements AutoCloseable {
    private final TransactionalStore store;
    private volatile PlaytestSettings playtest=PlaytestSettings.OFF;
    /** Alpha tester tracking and the starting allowance, from the server settings. */
    public void setPlaytest(PlaytestSettings settings){playtest=java.util.Objects.requireNonNull(settings);}
    public PlaytestSettings playtest(){return playtest;}
    /** The store underneath the services' cache, for the beta wipe only. The server must restart after using it. */
    public TransactionalStore rawStore(){return store;}
    private volatile boolean closedForReset;
    /** After the beta wipe: everyone joining is turned away until the server restarts, because caches still hold old data. */
    public void closeForReset(){closedForReset=true;}
    public boolean closedForReset(){return closedForReset;}
    private final EterniaServices services;
    private final RuntimeConfig config;
    private GameBridgeServer bridge;
    private final java.util.List<StoreOffers.Offer> offers;
    public EterniaRuntime(Path data,RuntimeConfig config) {
        this.config=config;
        if (!config.postgres()) store=new LocalFileStore(data.resolve("local-authority.bin"));
        else {
            var pool=DatabasePool.open(new DriverDataSource(config));
            var jdbc=new JdbcStore(pool);
            try { jdbc.migrate(); } catch(RuntimeException | Error failure) { pool.close(); throw failure; }
            store=jdbc;
        }
        services=new EterniaServices(store);
        try {
            GameplayContent.load(services,data);
            services.escrow().prepareHandoffIndex();
            offers=StoreOffers.load(data.resolve("store-offers.json"),services);
        } catch(RuntimeException failure) {
            if(store instanceof AutoCloseable closeable)try{closeable.close();}catch(Exception cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    public void startBridge(com.sun.net.httpserver.HttpHandler tebex) throws java.io.IOException {
        startBridge(tebex,java.util.Map.of());
    }
    public void startBridge(com.sun.net.httpserver.HttpHandler tebex,java.util.Map<String,Integer> packages) throws java.io.IOException {
        if (!config.bridgeToken().isEmpty()) {
            bridge=new GameBridgeServer(services,config);
            bridge.setOffers(offers);
            if(tebex!=null)bridge.setTebexPackages(packages);
            if(tebex!=null)bridge.mount("/v1/commerce/tebex",tebex);
            bridge.start();
        }
    }
    public EterniaServices services(){return services;}
    public RuntimeConfig config(){return config;}
    /** Each source receipt is stable: retries and repeated joins cannot mint more starter content. */
    public void welcome(UUID player,String name) { welcomeAccount(player,name); }
    public AccountService.Account welcomeAccount(UUID player,String name) {return services.batch(()->welcomeInBatch(player,name));}
    private AccountService.Account welcomeInBatch(UUID player,String name) {
        var account = services.welcomeAccount(player,name).account();
        Owner owner=Owner.player(player);
        grant(owner,"eternia:plot/free",OwnershipService.Kind.CAPABILITY);
        grant(owner,HousingService.MOVE_CREDIT,OwnershipService.Kind.QUANTITY);
        grant(owner,"eternia:mount/horse",OwnershipService.Kind.UNLOCK);
        grant(owner,"eternia:service/mailbox",OwnershipService.Kind.UNLOCK);
        // Free starter houses and decorations, chosen in the admin starter and shop menu. A newly added one reaches
        // existing players the next time they join.
        // Stations still being polished are never handed out, even where an older starter list marks them free.
        var starterItems = services.starters().free().stream()
            .filter(content -> !com.hexvane.eterniamod.production.Professions.comingSoonProp(content)).map(content -> starterGrant(owner, content,
            content.startsWith("eternia:house/") ? OwnershipService.Kind.UNLOCK : OwnershipService.Kind.QUANTITY)).toList();
        services.ownership().grantAll(starterItems);
        // Every player starts with a mailbox for their plot: mail is read and sent only there.
        grant(owner,"eternia:prop/qa_mailbox",OwnershipService.Kind.QUANTITY);
        // And a Crown Store Kiosk, free like the mailbox; the Crown Store itself is also a Journal tab.
        grant(owner,"eternia:prop/qa_crown_kiosk",OwnershipService.Kind.QUANTITY);
        services.ownership().grantAll(java.util.List.of("cut_stone", "red_masonry", "light_planks", "birch_beams", "lightwood_roof").stream()
            .map(id -> starterGrant(owner, "eternia:palette/" + id, OwnershipService.Kind.UNLOCK)).toList());
        grantGroundMaterials(owner);
        // Staff rank titles follow the player's permission groups, so a new or removed Admin, Mod or Builder sees it here.
        if(com.hypixel.hytale.server.core.permissions.PermissionsModule.get()!=null)com.hexvane.eterniamod.ranks.RankPermissions.syncTitles(services,player);
        var settings=playtest;
        if(settings.alpha())services.playtest().recordAlphaTester(player,name);
        if(services.playtest().isAlphaTester(player))services.ownership().grant(new OwnershipService.GrantRequest("alpha-tester:"+player,owner,PlaytestService.ALPHA_TITLE,OwnershipService.Kind.UNLOCK,1,null));
        services.playtest().grantStartingAllowance(player,settings.startingCrowns(),settings.startingCoins());
        if (settings.earnsCreatorBonus(player))
            services.playtest().grantCreatorBonus(player, settings.creatorBonus(),
                settings.creatorAllowance() == PlaytestSettings.CreatorAllowance.WEEKLY);
        services.seasons().ensureSelected(player);
        services.guilds().membership(player).ifPresent(m -> grant(Owner.guild(m.guildId()),"eternia:house/starter_guild_hall",OwnershipService.Kind.UNLOCK));
        return account;
    }
    private void grantGroundMaterials(Owner owner) {
        services.ownership().grantAll(java.util.List.of("cobblestone","grass","dirt","sand","gravel","cut_stone").stream()
            .map(id -> starterGrant(owner,"eternia:path/" + id,OwnershipService.Kind.UNLOCK)).toList());
    }
    private void grant(Owner owner,String content,OwnershipService.Kind kind) {
        services.ownership().grant(starterGrant(owner,content,kind));
    }
    private static OwnershipService.GrantRequest starterGrant(Owner owner,String content,OwnershipService.Kind kind) {
        return new OwnershipService.GrantRequest("starter-v1:"+owner.key()+":"+content,owner,content,kind,1,null);
    }
    public void welcomeGuild(UUID guild) {services.batch(()->{welcomeGuildInBatch(guild);return null;});}
    private void welcomeGuildInBatch(UUID guild) {
        if(services.guilds().find(guild).isEmpty())throw new IllegalArgumentException("Guild does not exist");
        Owner owner=Owner.guild(guild);
        grant(owner,"eternia:house/starter_guild_hall",OwnershipService.Kind.UNLOCK);
        grant(owner,"eternia:house/founders_hall",OwnershipService.Kind.UNLOCK);
        grantGroundMaterials(owner);
        grant(owner,HousingService.MOVE_CREDIT,OwnershipService.Kind.QUANTITY);
        grant(owner,"eternia:service/mailbox",OwnershipService.Kind.UNLOCK);
    }
    @Override public void close() {
        if (bridge!=null) bridge.close();
        if (store instanceof AutoCloseable closeable) try{closeable.close();}catch(Exception e){throw new IllegalStateException("Could not close Eternia data store",e);}
    }
}
