package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/** Hytale-free entry point. Production bootstrap must select a durable store and fail closed on errors. */
public final class EterniaServices {
    private final com.hexvane.eterniamod.persistence.BatchedStore batched;
    private final AccountService accounts;
    private final OwnershipService ownership;
    private final CreatorCodes creatorCodes;
    private final CreatorProfiles creators;
    private final EconomyService economy;
    private final JournalService journal;
    private final HousingService housing;
    private final HexCounts hexes;
    private final GuildService guilds;
    private final EscrowService escrow;
    private final MailService mail;
    private final MarketService market;
    private final TradeService trades;
    private final SeasonService seasons;
    private final ProvenanceService provenance;
    private final CommerceService commerce;
    private final PremiumService premium;
    private final CurrencyGrantService currencyGrants;
    private final PlaytestService playtest;
    private final RankService ranks;
    private final StarterContentService starters;
    private final GuildCrownService guildCrowns;
    private final WildLandService wildLand;
    private final CollectionService collection;
    private final CommerceIngressService commerceIngress;
    private final ActivitySourceService activitySources;
    private final PartyService parties;
    private final DiscoveryService discoveries;
    private final MemoryService memories;
    private final GoblinLedgerService goblins;
    private final GuildBenefitService guildBenefits;
    private final GuildCommunicationService guildCommunications;
    private final FriendService friends;
    private final PortalService portals;
    private final TravelService travel;
    private final TelemetryService telemetry;
    private final LootChestService lootChests;
    private final TutorialService tutorial;
    private final com.hexvane.eterniamod.stats.StatsService stats;
    private final KillTitleGoals killTitles;
    private final com.hexvane.eterniamod.chat.ChatPreferences chatPreferences;
    public EterniaServices(TransactionalStore store,Clock clock,Supplier<UUID> ids) { this(store,clock,ids,RankRewards.load()); }
    /** With a given rank reward set instead of the bundled one, so a test runs one rank service, as the game does. */
    public EterniaServices(TransactionalStore store,Clock clock,Supplier<UUID> ids,RankRewards rankRewards) {
        batched=new com.hexvane.eterniamod.persistence.BatchedStore(store);
        store=batched;
        accounts=new AccountService(batched,clock,ids);ownership=new OwnershipService(batched,clock,ids);
        creatorCodes=new CreatorCodes(store,clock,ids,ownership);
        creators=new CreatorProfiles(store,clock,ids,ownership);
        economy=new EconomyService(store,clock,ids);journal=new JournalService(batched,clock,ids);
        guilds=new GuildService(store,clock,ids);hexes=new HexCounts(store,clock,ids,ownership);housing=new HousingService(batched,clock,ids,ownership,journal,economy,hexes);
        escrow=new EscrowService(store,clock,ids);mail=new MailService(store,clock,ids,escrow);
        market=new MarketService(store,clock,ids,economy,escrow);trades=new TradeService(store,clock,ids,economy,escrow);
        provenance=new ProvenanceService(batched,clock,ids);premium=new PremiumService(store,clock,ids,ownership);commerce=new CommerceService(store,clock,ids,ownership,premium);
        seasons=new SeasonService(store,clock,ids,ownership,economy,premium);
        currencyGrants=new CurrencyGrantService(store,clock,ids,premium,economy);
        playtest=new PlaytestService(store,clock,ids,premium,economy);
        ranks=new RankService(store,clock,ids,ownership,rankRewards);
        commerce.onEntitlementsChanged((tx,owner)->{if(owner.kind()==Owner.Kind.PLAYER)ranks.syncPaidIn(tx,owner.id());});
        commerce.onReversed((tx,owner,content)->{if(owner.kind()==Owner.Kind.PLAYER)ranks.refundedIn(tx,owner.id(),content);});
        starters=new StarterContentService(store,clock,ids);
        guildCrowns=new GuildCrownService(store,clock,ids);
        wildLand=new WildLandService(store,clock,ids,economy);
        collection=new CollectionService(store,clock,ids,ownership);
        commerceIngress=new CommerceIngressService(store,clock,ids,commerce);
        activitySources=new ActivitySourceService(batched,clock,ids,seasons,economy);
        parties=new PartyService(store,clock,ids);
        discoveries=new DiscoveryService(store,clock,ids,ownership);
        memories=new MemoryService(store,clock,ids);
        goblins=new GoblinLedgerService(store,clock,ids);
        guildBenefits=new GuildBenefitService(store,clock,ids,ownership);
        guildCommunications=new GuildCommunicationService(store,clock,ids);
        friends=new FriendService(store,clock,ids);
        // Small social tables read on every menu open and panel refresh are kept in memory, updated on commit.
        friends.keepInMemory(batched);parties.keepInMemory(batched);guilds.keepInMemory(batched);
        portals=new PortalService(batched,clock,ids,friends,guilds);
        travel=new TravelService(store,clock,ids,economy);
        telemetry=new TelemetryService(store,clock,ids);
        lootChests=new LootChestService(store,clock,ids);
        tutorial=new TutorialService(store,clock,ids);
        killTitles=new KillTitleGoals(ownership);
        stats=new com.hexvane.eterniamod.stats.StatsService(store,clock,killTitles);
        chatPreferences=new com.hexvane.eterniamod.chat.ChatPreferences(store);
    }
    public EterniaServices(TransactionalStore store) { this(store,Clock.systemUTC(),UUID::randomUUID); }
    /** Hears of each purchase in either store once it is saved. Runs on the buyer's storage worker: only hand it on, never wait. */
    public void onStoreSale(java.util.function.Consumer<StoreSale> listener) {
        Objects.requireNonNull(listener);
        java.util.function.Consumer<StoreSale> afterwards = sale -> batched.afterCommit(() -> listener.accept(sale));
        premium.onSold(afterwards);
        commerce.onSold(afterwards);
    }
    /** A short group of domain calls sharing one transaction. Never invoke world or network work here. */
    public <T> T batch(Supplier<T> work) { return batched.batch(work); }
    /** Bounded, invalidated display data. Callers must return immutable values and keep native/network work outside. */
    public <T>T readView(Object key,java.time.Duration ttl,Supplier<T> work){return batched.readView(key,ttl,work);}
    /** Authenticated game login only. Existing accounts never receive the new-player gift retroactively. */
    public boolean welcomePlayer(UUID player,String name) {
        return welcomeAccount(player, name).first();
    }
    public AccountService.Login welcomeAccount(UUID player,String name) {
        return batch(()->{
            var login = accounts.login(player, name);
            boolean first = login.first();
            var owner = Owner.player(player);
            for (String pet : List.of("eternia:pet/bunny", "eternia:pet/mouse", "eternia:pet/squirrel")) {
                ownership.grant(new OwnershipService.GrantRequest("starter-v1:" + owner.key() + ":" + pet,
                    owner, pet, OwnershipService.Kind.QUANTITY, 1, null));
            }
            telemetry.markActive(player);
            if(first)economy.welcomeNewPlayer(player);
            // An Eternal subscription that lapsed without a provider callback is caught here.
            ranks.syncPaid(player);
            if (!first) batched.transaction(tx -> {
                tx.find(com.hexvane.eterniamod.stats.StatsService.PLAYER, player.toString())
                    .ifPresent(saved -> killTitles.award(tx, player, saved.fields()));
                return null;
            });
            return login;
        });
    }
    public AccountService accounts(){return accounts;}
    public HexCounts hexes(){return hexes;}
    public CreatorCodes creatorCodes(){return creatorCodes;}
    public CreatorProfiles creators(){return creators;}
    /** The batched domain store, for feature services outside this package (moderation_ namespaces). */
    public com.hexvane.eterniamod.persistence.TransactionalStore store(){return batched;}
    public OwnershipService ownership(){return ownership;}
    public EconomyService economy(){return economy;}
    public JournalService journal(){return journal;}
    public HousingService housing(){return housing;}
    public GuildService guilds(){return guilds;}
    public EscrowService escrow(){return escrow;}
    public MailService mail(){return mail;}
    public MarketService market(){return market;}
    public TradeService trades(){return trades;}
    public SeasonService seasons(){return seasons;}
    public ProvenanceService provenance(){return provenance;}
    public CommerceService commerce(){return commerce;}
    public PremiumService premium(){return premium;}
    public CurrencyGrantService currencyGrants(){return currencyGrants;}
    public PlaytestService playtest(){return playtest;}
    public RankService ranks(){return ranks;}
    /** The houses and decorations every player gets free. */
    public StarterContentService starters(){return starters;}
    /** Each guild's own Crowns. */
    public GuildCrownService guildCrowns(){return guildCrowns;}
    public WildLandService wildLand(){return wildLand;}
    public CollectionService collection(){return collection;}
    public CommerceIngressService commerceIngress(){return commerceIngress;}
    public ActivitySourceService activitySources(){return activitySources;}
    public PartyService parties(){return parties;}
    public DiscoveryService discoveries(){return discoveries;}
    public MemoryService memories(){return memories;}
    /** Each player's own goblin campaign steps. */
    public GoblinLedgerService goblins(){return goblins;}
    public GuildBenefitService guildBenefits(){return guildBenefits;}
    public GuildCommunicationService guildCommunications(){return guildCommunications;}
    public FriendService friends(){return friends;}
    /** Teleporter pads and each player's own list of them. */
    public PortalService portals(){return portals;}
    public TravelService travel(){return travel;}
    public TelemetryService telemetry(){return telemetry;}
    public LootChestService lootChests(){return lootChests;}
    public TutorialService tutorial(){return tutorial;}
    public com.hexvane.eterniamod.stats.StatsService stats(){return stats;}
    public com.hexvane.eterniamod.chat.ChatPreferences chatPreferences(){return chatPreferences;}
    public record Overview(UUID playerId,AccountService.Account account,EconomyService.Balance coins,
        List<OwnershipService.Grant> grants,HousingService.Slot housing,GuildService.Membership guild) {}
    /** Read projection for an already-authorized caller. Do not expose this without account authorization. */
    public Overview overview(UUID playerId) {
        return batch(()->new Overview(playerId,accounts.find(playerId).orElse(null),economy.balance(Owner.player(playerId)),
            ownership.grants(Owner.player(playerId)),housing.home(Owner.player(playerId)).orElse(null),guilds.membership(playerId).orElse(null)));
    }
}
