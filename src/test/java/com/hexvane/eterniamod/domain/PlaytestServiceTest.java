package com.hexvane.eterniamod.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.persistence.LocalFileStore;
import com.hexvane.eterniamod.runtime.PlaytestSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlaytestServiceTest {
    private final InMemoryStore store = new InMemoryStore();
    private final EterniaServices services = new EterniaServices(store);
    private final UUID tester = UUID.randomUUID(), early = UUID.randomUUID();

    @Test void approvedHeraldTitleSurvivesBothResetsAndRetry() {
        services.welcomePlayer(tester, "Creator");
        services.welcomePlayer(early, "Other");
        var owner = Owner.player(tester);
        var other = Owner.player(early);
        var ownership = services.ownership();
        var grant = ownership.grantCreatorTitle(tester);
        assertEquals(grant.id(), ownership.grantCreatorTitle(tester).id());
        assertFalse(ownership.owns(other, PlaytestService.HERALD_TITLE));
        PlayerReset.queue(services, "Creator", "Staff");
        PlayerReset.finish(services, tester, java.util.Set.of());
        assertTrue(ownership.owns(owner, PlaytestService.HERALD_TITLE));
        PlaytestService.wipeForBeta(store, Instant.now());
        assertTrue(ownership.owns(owner, PlaytestService.HERALD_TITLE));
        services.welcomePlayer(tester, "Renamed");
        assertEquals(grant.id(), ownership.grantCreatorTitle(tester).id());
        assertEquals(1, ownership.grants(owner).stream().filter(g -> g.contentId().equals(PlaytestService.HERALD_TITLE)).count());
        assertFalse(ownership.owns(other, PlaytestService.HERALD_TITLE));
    }

    @Test void seasonAndOrdinaryGrantsCannotMakeAnApprovedCreator() {
        services.welcomePlayer(tester, "Player");
        var owner = Owner.player(tester);
        var reward = new SeasonService.Reward(SeasonService.Track.FREE, 1, 0, PlaytestService.HERALD_TITLE,
            OwnershipService.Kind.UNLOCK, 1);
        var pass = new SeasonService.Definition("eternia:test", "Test", List.of(1L), List.of(reward), List.of());
        assertThrows(DomainException.class, () -> services.seasons().register(pass));
        assertThrows(DomainException.class, () -> services.ownership().grant(new OwnershipService.GrantRequest(
            PlaytestService.heraldReceipt(owner.key()), owner, reward.contentId(), reward.kind(), 1, null)));
        assertFalse(services.ownership().owns(owner, reward.contentId()));
        // A title awarded by an older catalog entry is not evidence of staff approval.
        store.transaction(tx -> {
            tx.save("grant", DomainSupport.key("old-season"), 0, Map.of("owner", owner.key(),
                "content", reward.contentId(), "kind", "UNLOCK", "quantity", "1", "available", "1",
                "until", "", "revoked", "false", "receipt", "old-season"));
            return null;
        });
        assertTrue(services.ownership().owns(owner, reward.contentId()));
        var collection = services.collection();
        collection.register(new CollectionService.Definition(reward.contentId(), "Herald",
            CollectionService.Kind.PREFIX_TITLE, "", "Herald"));
        assertFalse(collection.ownedForTitleMenu(tester).contains(reward.contentId()));
        assertThrows(DomainException.class, () -> collection.equip(tester, reward.contentId()));
        assertThrows(DomainException.class, () -> services.creatorCodes().issue(tester, 1));
        services.ownership().grantCreatorTitle(tester);
        assertTrue(collection.ownedForTitleMenu(tester).contains(reward.contentId()));
        assertEquals(reward.contentId(), collection.equip(tester, reward.contentId()).prefix());
        assertEquals(reward.contentId(), collection.renderState(java.util.Set.of(tester)).selections().get(tester).prefix());
        assertDoesNotThrow(() -> services.creatorCodes().issue(tester, 1));
        services.ownership().revokeSource(PlaytestService.heraldReceipt(owner.key()));
        assertEquals("", collection.selection(tester).prefix());
        assertFalse(collection.ownedForTitleMenu(tester).contains(reward.contentId()));
        var rendered = collection.renderState(java.util.Set.of(tester));
        assertEquals("", rendered.selections().get(tester).prefix());
        assertTrue(rendered.needsRepair());
        assertEquals(1, collection.reconcileEntitlements());
        assertFalse(collection.renderState(java.util.Set.of(tester)).needsRepair());
        assertTrue(services.ownership().owns(owner, reward.contentId()), "Legacy grant history is preserved");
        assertThrows(DomainException.class, () -> services.creatorCodes().issue(tester, 1));
    }

    @Test void staffCanApproveAFormerCreatorAgain() {
        services.welcomePlayer(tester, "ReturningCreator");
        var ownership = services.ownership();
        var owner = Owner.player(tester);
        var original = ownership.grantCreatorTitle(tester);
        ownership.revokeSource(PlaytestService.heraldReceipt(owner.key()));
        assertThrows(DomainException.class, () -> services.creatorCodes().issue(tester, 1));

        var restored = ownership.grantCreatorTitle(tester);
        assertEquals(original, restored);
        assertEquals(restored, ownership.grantCreatorTitle(tester));
        assertEquals(1, ownership.grants(owner).stream().filter(g -> g.id().equals(original.id())).count());
        assertDoesNotThrow(() -> services.creatorCodes().issue(tester, 1));
    }

    @Test void guestRedemptionKeepsTheOriginalCreatorAndCannotSpendAUseTwice() {
        services.welcomePlayer(tester, "Creator");
        services.welcomePlayer(early, "Viewer");
        var codes = services.creatorCodes();
        assertThrows(DomainException.class, () -> codes.issue(tester, 1));
        services.ownership().grantCreatorTitle(tester);
        String code = codes.issue(tester, 2);
        assertThrows(DomainException.class, () -> codes.redeem(tester, code));
        assertTrue(codes.redeem(early, code.toLowerCase(java.util.Locale.ROOT)));
        assertFalse(codes.redeem(early, code));
        String another = codes.issue(tester, 1);
        assertThrows(DomainException.class, () -> codes.redeem(early, another));
        PlayerReset.queue(services, "Viewer", "Staff");
        PlayerReset.finish(services, early, java.util.Set.of());
        PlaytestService.wipeForBeta(store, Instant.now());
        services.welcomePlayer(early, "Renamed");
        assertFalse(codes.redeem(early, code));
        assertEquals(tester, codes.attributedCreator(early).orElseThrow());
        assertTrue(services.ownership().owns(Owner.player(early), CreatorCodes.TITLE));
        UUID second = UUID.randomUUID(), third = UUID.randomUUID();
        services.welcomePlayer(second, "Second");
        services.welcomePlayer(third, "Third");
        assertTrue(codes.redeem(second, code));
        assertThrows(DomainException.class, () -> codes.redeem(third, code));
        assertTrue(codes.attributedCreator(third).isEmpty());
        assertFalse(services.ownership().owns(Owner.player(third), CreatorCodes.TITLE));
        assertTrue(codes.redeem(third, another));
    }

    @Test void betaOutfitsAndDecorationsCanBeClaimedAsUnlocks() {
        var id = SeasonService.BETA_PASS;
        var thresholds = java.util.stream.LongStream.rangeClosed(1, 25).boxed().toList();
        var outfit = new SeasonService.Reward(SeasonService.Track.FREE, 1, 0,
            "eternia:outfit/citadel_traveler", OwnershipService.Kind.UNLOCK, 1);
        for (var invalid : List.of(
            new SeasonService.Reward(outfit.track(), 1, 0, outfit.contentId(), outfit.kind(), 2),
            new SeasonService.Reward(outfit.track(), 1, 0, "eternia:prop/station_farmer", outfit.kind(), 1))) {
            assertThrows(DomainException.class, () -> new SeasonService.Definition(id, "Beta", thresholds, List.of(invalid), List.of()));
        }
        services.welcomePlayer(tester, "Tester");
        var lamp = new SeasonService.Reward(outfit.track(), 1, 1, "eternia:prop/aqua_lamp", outfit.kind(), 1);
        services.seasons().register(new SeasonService.Definition(id, "Beta", thresholds, List.of(outfit, lamp), List.of()));
        services.seasons().select(tester, id);
        services.seasons().recordActivity(new SeasonService.Activity(UUID.randomUUID(), tester, SeasonService.ActivityKind.MINE,
            "ore", 1, 1, "mine:outfit", true));
        services.seasons().claimReward(tester, id, outfit.track(), 1, 0);
        assertTrue(services.ownership().owns(Owner.player(tester), outfit.contentId()));
        services.seasons().claimReward(tester, id, lamp.track(), 1, 1);
        assertTrue(services.ownership().owns(Owner.player(tester), lamp.contentId()));
    }

    @Test void betaCosmeticsCanBeEarnedAndReplenishedAfterAPlaytestReset() {
        var id = SeasonService.BETA_PASS;
        var thresholds = java.util.stream.LongStream.rangeClosed(1, 25).boxed().toList();
        var lamp = new SeasonService.Reward(SeasonService.Track.FREE, 1, 0, "eternia:prop/aqua_lamp", OwnershipService.Kind.QUANTITY, 1);
        var paid = new SeasonService.Reward(SeasonService.Track.PAID, 2, 0, lamp.contentId(), lamp.kind(), 1);
        assertThrows(DomainException.class, () -> new SeasonService.Definition(id, "Beta", thresholds, List.of(paid), List.of()));
        var mine = new SeasonService.Reward(SeasonService.Track.FREE, 1, 0, "eternia:prop/station_miner", lamp.kind(), 1);
        assertThrows(DomainException.class, () -> new SeasonService.Definition(id, "Beta", thresholds, List.of(mine), List.of()));
        var definition = new SeasonService.Definition(id, "Beta", thresholds, List.of(lamp), List.of());
        services.welcomePlayer(tester, "Tester");
        services.seasons().register(definition);
        services.seasons().select(tester, id);
        assertFalse(services.seasons().purchasable(id, Instant.now()));
        services.seasons().recordActivity(new SeasonService.Activity(UUID.randomUUID(), tester, SeasonService.ActivityKind.MINE,
            "ore", 1, 2, "mine:test", true));
        services.seasons().claimReward(tester, id, SeasonService.Track.FREE, 1, 0);
        var owner = Owner.player(tester);
        services.ownership().reserve(owner, lamp.contentId(), 1, "placed-beta-lamp");
        assertEquals(0, services.ownership().available(owner, lamp.contentId()));
        var preview=PlaytestService.previewLaunch(store);
        assertEquals(1,preview.betaClaims());
        assertEquals(0,preview.incompleteClaims());
        assertEquals(0,services.ownership().available(owner,lamp.contentId()));
        assertFalse(services.playtest().isAlphaTester(tester));
        PlaytestService.wipeForBeta(store, Instant.now());
        assertEquals(1, services.ownership().available(owner, lamp.contentId()));
        assertTrue(services.seasons().isClaimed(tester, id, SeasonService.Track.FREE, 1, 0));
        PlaytestService.wipeForBeta(store, Instant.now());
        assertEquals(1, services.ownership().available(owner, lamp.contentId()));
    }

    @Test void launchPreviewCountsHeldMoneySeparatelyAndFlagsAnOrphanClaim() {
        services.welcomePlayer(tester,"Tester");
        services.economy().reserve(Owner.player(tester),100,"pending trade");
        services.premium().creditLocalExample(tester,80,"local-playground:launch");
        store.transaction(tx->{
            tx.save("premium_wallet",early.toString(),0,Map.of("balance","-10"));
            tx.save(GuildCrownService.WALLET,UUID.randomUUID().toString(),0,Map.of("balance","25"));
            tx.save(SeasonService.BETA_CLAIMS,"missing",0,Map.of("owner",Owner.player(tester).key()));
            return null;
        });
        var expected=new PlaytestService.LaunchPreview(400,100,80,10,25,1,1);
        assertEquals(expected,PlaytestService.previewLaunch(store));
        assertEquals(expected,PlaytestService.previewLaunch(store));
        assertEquals(DomainException.Code.INVALID_STATE,
            assertThrows(DomainException.class, () -> PlaytestService.wipeForBeta(store, Instant.now())).code());
        assertEquals(expected,PlaytestService.previewLaunch(store));
        assertEquals(100,services.economy().balance(Owner.player(tester)).reserved());
        assertFalse(services.playtest().isAlphaTester(tester));
    }

    @Test void personalResetChecksAllOwnersNamedOnABetaReward() {
        services.welcomePlayer(tester, "Recipient");
        var owner = Owner.player(tester);
        var grant = services.ownership().grant(new OwnershipService.GrantRequest(
            "season:test-claim", owner, "eternia:title/field_tester", OwnershipService.Kind.UNLOCK, 1, null));
        store.transaction(tx -> {
            tx.save(SeasonService.BETA_CLAIMS, grant.id(), 0, Map.of("owner", Owner.player(early).key()));
            PlayerReset.preflight(tx, UUID.randomUUID());
            return null;
        });
        PlayerReset.queue(services, "Recipient", "Staff");
        assertThrows(IllegalStateException.class, () -> store.transaction(tx -> {
            PlayerReset.preflight(tx, tester);
            return null;
        }));
        assertThrows(IllegalStateException.class, () -> PlayerReset.finish(services, tester, java.util.Set.of()));
        assertTrue(services.ownership().owns(owner, grant.contentId()));
    }

    @Test void launchPreviewChecksRewardDetailsEvenWhenTheOwnerMatches() {
        var owner = Owner.player(tester);
        var title = "eternia:title/field_tester";
        var changes = Map.of("content", "eternia:title/someone_else", "kind", "QUANTITY",
            "quantity", "3", "until", "2027-01-01T00:00:00Z", "receipt", "different-source");
        for (var change : changes.entrySet()) {
            String source = "season:" + DomainSupport.key(change.getKey());
            var grant = services.ownership().grant(new OwnershipService.GrantRequest(
                source, owner, title, OwnershipService.Kind.UNLOCK, 1, null));
            store.transaction(tx -> {
                tx.save(SeasonService.BETA_CLAIMS, grant.id(), 0, Map.of("owner", owner.key()));
                DomainSupport.save(tx, tx.find("grant", grant.id()).orElseThrow(), change.getKey(), change.getValue());
                return null;
            });
        }
        var preview = PlaytestService.previewLaunch(store);
        assertEquals(changes.size(), preview.betaClaims());
        assertEquals(changes.size(), preview.incompleteClaims());
        assertThrows(DomainException.class, () -> PlaytestService.wipeForBeta(store, Instant.now()));
        assertEquals(preview, PlaytestService.previewLaunch(store));
    }

    @Test void onlyApprovedBetaCreatorsReceiveTheBonus() {
        var env = new java.util.HashMap<>(Map.of("ETERNIA_BETA_CREATORS", tester.toString(),
            "ETERNIA_BETA_CREATOR_BONUS", "700", "ETERNIA_BETA_CREATOR_ALLOWANCE", "once"));
        assertTrue(PlaytestSettings.from(env).earnsCreatorBonus(tester));
        assertFalse(PlaytestSettings.from(env).earnsCreatorBonus(early));
        env.put("ETERNIA_ALPHA", "true");
        assertFalse(PlaytestSettings.from(env).earnsCreatorBonus(tester));
        env.remove("ETERNIA_ALPHA");
        env.put("ETERNIA_BETA_CREATOR_ALLOWANCE", "off");
        assertFalse(PlaytestSettings.from(env).earnsCreatorBonus(tester));
    }

    @Test void weeklyCreatorBonusPaysOnlyOncePerUtcWeekAndResetsWithPlayMoney() {
        var sunday = new EterniaServices(store, java.time.Clock.fixed(Instant.parse("2026-12-06T23:59:59Z"),
            java.time.ZoneOffset.UTC), UUID::randomUUID);
        var monday = new EterniaServices(store, java.time.Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"),
            java.time.ZoneOffset.UTC), UUID::randomUUID);
        sunday.welcomePlayer(tester, "Tester");
        assertTrue(sunday.playtest().grantStartingAllowance(tester, 100, 0));
        assertTrue(sunday.playtest().grantCreatorBonus(tester, 700, false));
        assertFalse(sunday.playtest().grantCreatorBonus(tester, 300, true));
        assertFalse(monday.playtest().grantCreatorBonus(tester, 300, false));
        assertTrue(monday.playtest().grantCreatorBonus(tester, 300, true));
        assertFalse(sunday.playtest().grantCreatorBonus(tester, 700, true));
        assertEquals(1100, monday.premium().balance(tester).available());
        PlayerReset.queue(monday, "Tester", "Staff");
        PlayerReset.finish(monday, tester, java.util.Set.of());
        monday.welcomePlayer(tester, "Tester");
        assertTrue(monday.playtest().grantCreatorBonus(tester, 300, true));
        assertEquals(300, monday.premium().balance(tester).available());
        PlaytestService.wipeForBeta(store, Instant.now());
        assertEquals(0, monday.premium().balance(tester).available());
    }

    @Test void theStartingAllowanceIsGivenOnceEvenIfTheAmountChanges() {
        services.welcomePlayer(tester, "Tester");
        long coinsBefore = services.economy().balance(Owner.player(tester)).available();
        assertTrue(services.playtest().grantStartingAllowance(tester, 5000, 2000));
        assertFalse(services.playtest().grantStartingAllowance(tester, 5000, 2000), "only once");
        assertFalse(services.playtest().grantStartingAllowance(tester, 9000, 9000), "raising the amount later gives nothing more");
        assertEquals(5000, services.premium().balance(tester).available());
        assertEquals(coinsBefore + 2000, services.economy().balance(Owner.player(tester)).available());
        assertFalse(services.playtest().grantStartingAllowance(UUID.randomUUID(), 0, 0), "nothing to give when both are zero");
    }

    @Test void theBetaWipeKeepsOnlyTheAlphaTesters() {
        services.welcomePlayer(tester, "Tester");
        services.playtest().recordAlphaTester(tester, "Tester");
        services.welcomePlayer(early, "Early");   // joined before testers were recorded: no alpha_tester row yet
        services.playtest().grantStartingAllowance(tester, 5000, 2000);
        services.memories().record(tester, List.of(new MemoryService.Entry("Kweebec", "t", "l", 1)));

        var preview = PlaytestService.preview(store);
        assertEquals(2, preview.alphaTesters(), "the preview counts the early player too");
        assertTrue(preview.total() > 0);
        assertFalse(preview.records().containsKey(PlaytestService.ALPHA_TESTERS));
        assertTrue(services.accounts().find(tester).isPresent(), "a preview changes nothing");

        var report = PlaytestService.wipeForBeta(store, Instant.parse("2026-12-01T00:00:00Z"));
        assertEquals(2, report.alphaTesters());
        assertEquals(List.of(PlaytestService.ALPHA_TESTERS), store.transaction(tx -> tx.namespaces()), "nothing else is left");

        var fresh = new EterniaServices(store);
        assertTrue(fresh.playtest().isAlphaTester(tester));
        assertTrue(fresh.playtest().isAlphaTester(early), "players who joined before testers were recorded keep the title too");
        assertTrue(fresh.accounts().find(tester).isEmpty(), "accounts are gone");
        assertEquals(0, fresh.premium().balance(tester).available(), "Crowns are gone");
        assertTrue(fresh.memories().recorded(tester).isEmpty(), "memories are gone");
        assertTrue(fresh.welcomePlayer(tester, "Tester") && fresh.playtest().grantStartingAllowance(tester, 100, 0), "the beta allowance can be given again");
    }

    @Test void theWipeWorksOnTheFileStore(@TempDir Path folder) throws Exception {
        try (var file = new LocalFileStore(folder.resolve("store.bin"))) {
            var s = new EterniaServices(file);
            s.welcomePlayer(tester, "Tester");
            PlaytestService.wipeForBeta(file, Instant.now());
            assertEquals(List.of(PlaytestService.ALPHA_TESTERS), file.transaction(tx -> tx.namespaces()));
        }
    }

    @Test void settingsAreReadAndCheckedAndOffByDefault() {
        assertEquals(PlaytestSettings.OFF, PlaytestSettings.from(Map.of()));
        var alpha = PlaytestSettings.from(Map.of("ETERNIA_ALPHA", "true", "ETERNIA_STARTING_CROWNS", "5000", "ETERNIA_STARTING_COINS", " 2500 "));
        assertTrue(alpha.alpha());
        assertEquals(5000, alpha.startingCrowns());
        assertEquals(2500, alpha.startingCoins());
        assertThrows(IllegalArgumentException.class, () -> PlaytestSettings.from(Map.of("ETERNIA_ALPHA", "yes")));
        assertThrows(IllegalArgumentException.class, () -> PlaytestSettings.from(Map.of("ETERNIA_STARTING_CROWNS", "-1")));
        assertThrows(IllegalArgumentException.class, () -> PlaytestSettings.from(Map.of("ETERNIA_STARTING_COINS", "lots")));
    }

    @Test void theAlphaTesterTitleShips() throws Exception {
        String json = Files.readString(Path.of("src/main/resources/Server/EterniaMod/Collections/alpha_tester.json"));
        assertTrue(json.contains("\"id\":\"" + PlaytestService.ALPHA_TITLE + "\""));
        assertTrue(Files.readAllLines(Path.of("src/main/resources/Server/EterniaMod/Collections/catalog.index")).contains("alpha_tester.json"));
        assertTrue(Files.readString(Path.of("src/main/resources/Server/Languages/en-US/eternia_titles.lang")).contains("alpha_tester.name = Alpha Tester"));
    }
}
