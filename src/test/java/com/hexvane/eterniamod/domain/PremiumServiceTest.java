package com.hexvane.eterniamod.domain;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PremiumServiceTest {
    final EterniaServices s=new EterniaServices(new InMemoryStore());final UUID player=UUID.randomUUID();
    PremiumServiceTest(){s.accounts().recordAuthenticatedLogin(player,"CrownTester");s.commerce().register(new CommerceService.Product("topup",1,"500 Crowns",List.of(new CommerceService.Benefit(PremiumService.CROWNS,OwnershipService.Kind.QUANTITY,500,false)),false));}
    CommerceService.Purchase topup(String tx){return s.commerce().fulfill(new CommerceService.VerifiedPurchase("tebex",tx,"topup","topup",1,Owner.player(player),1,"",null,null));}
    PremiumService.Item item(int revision,long price,OwnershipService.Kind kind){var i=new PremiumService.Item("eternia:store/chair",revision,"Reading Chair","A cozy seat.","Furnishings",price,List.of(new CommerceService.Benefit("eternia:prop/chair",kind,1,false)));s.premium().register(i);return i;}
    @Test void verifiedTopupAndPurchaseAreAtomicAndRetrySafe(){
        topup("one");topup("one");assertEquals(500,s.premium().balance(player).available());assertEquals(0,s.economy().balance(Owner.player(player)).available());item(1,300,OwnershipService.Kind.QUANTITY);
        var order=s.premium().purchase(player,"eternia:store/chair",1,300,"click");assertEquals(order,s.premium().purchase(player,"eternia:store/chair",1,300,"click"));
        assertEquals(200,s.premium().balance(player).available());assertEquals(1,s.ownership().available(Owner.player(player),"eternia:prop/chair"));
        assertThrows(DomainException.class,()->s.premium().purchase(player,"eternia:store/chair",1,300,"another"));assertEquals(1,s.premium().orders(player).size());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "Season Banner,A banner stand for your plot. Buy season passes here without going to the Hub.",
        "Season Board,A notice board for your plot with the season poster pinned up. Buy season passes here without going to the Hub.",
        "Season Board,A notice board for your plot with the season poster pinned up. Buy Season Passes here without going to the Hub."
    })
    void seasonBoardUpgradesExistingCatalogAndKeepsPurchases(String name, String description,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path data) {
        String sku = "eternia:store/qa_season_board", prop = "eternia:prop/qa_season_board";
        s.premium().register(new PremiumService.Item(sku,1,name,description,"Quick access",300,
            List.of(new CommerceService.Benefit(prop,OwnershipService.Kind.QUANTITY,1,false))));
        topup("one");
        var original = s.premium().purchase(player,sku,1,300,"original");
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        var listed = s.premium().listed().stream().filter(i -> i.id().equals(sku)).toList();
        assertEquals(1, listed.size());
        assertEquals(2, listed.getFirst().revision());
        assertEquals(300, listed.getFirst().price());
        assertEquals(original,s.premium().purchase(player,sku,1,300,"original"));
        assertEquals(1,s.ownership().available(Owner.player(player),prop));
        assertEquals(200,s.premium().balance(player).available());
    }
    @Test void loadingCatalogRetiresCornKingAndPreservesPriorOrders(@org.junit.jupiter.api.io.TempDir java.nio.file.Path data){
        String sku="eternia:store/corn_buddy_crowned";
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        assertFalse(s.premium().listed().stream().anyMatch(item->item.id().equals(sku)));
        s.premium().setListed(sku,true);
        topup("one");topup("two");
        var oldOrder=s.premium().purchase(player,sku,2,750,"old");
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        assertEquals(oldOrder,s.premium().purchase(player,sku,2,750,"old"));
        assertEquals("This item is no longer in the store.",assertThrows(DomainException.class,
            ()->s.premium().purchase(player,sku,2,750,"new")).getMessage());
        assertEquals(1,s.ownership().available(Owner.player(player),"eternia:pet/corn_buddy_crowned"));
    }
    @Test void loadingCatalogTakesTheTestItemsOffSaleAndKeepsWhatWasBought(@org.junit.jupiter.api.io.TempDir java.nio.file.Path data){
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        topup("one");
        // As on a server that sold them before this version.
        s.premium().setListed("eternia:store/birdbath",true);
        s.premium().purchase(player,"eternia:store/birdbath",1,70,"old");
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        var onSale=s.premium().listed().stream().map(PremiumService.Item::id).toList();
        for(String id:List.of("traveler","citadel_jacket","rootling","cacti","birdbath","garden_well"))
            assertFalse(onSale.contains("eternia:store/"+id),id);
        assertTrue(onSale.contains("eternia:store/flower_bed"));
        assertThrows(DomainException.class,()->s.premium().purchase(player,"eternia:store/birdbath",1,70,"new"));
        assertEquals(1,s.ownership().available(Owner.player(player),"eternia:prop/birdbath"));
    }
    @Test void loadedCornBuddyPriceAppliesOnlyToNewOrders(@org.junit.jupiter.api.io.TempDir java.nio.file.Path data) {
        String sku = "eternia:store/corn_buddy", pet = "eternia:pet/corn_buddy";
        s.premium().register(new PremiumService.Item(sku,1,"Corn Buddy","Original listing","Companions",500,
            List.of(new CommerceService.Benefit(pet,OwnershipService.Kind.QUANTITY,1,false))));
        topup("one");
        var original = s.premium().purchase(player,sku,1,500,"original");
        com.hexvane.eterniamod.runtime.GameplayContent.load(s,data);
        assertEquals(original,s.premium().purchase(player,sku,1,500,"original"));
        UUID buyer = UUID.randomUUID();
        s.accounts().recordAuthenticatedLogin(buyer,"NewBuyer");
        s.commerce().fulfill(new CommerceService.VerifiedPurchase("tebex","two","topup","topup",1,Owner.player(buyer),2,"",null,null));
        assertThrows(DomainException.class,()->s.premium().purchase(buyer,sku,1,500,"stale"));
        s.premium().purchase(buyer,sku,2,750,"current");
        assertEquals(250,s.premium().balance(buyer).available());
        assertEquals(1,s.ownership().available(Owner.player(player),pet));
        assertEquals(1,s.ownership().available(Owner.player(buyer),pet));
    }
    @Test void concurrentOrdersCannotOverspend()throws Exception{
        topup("one");var credit=new PremiumService.Item("eternia:store/move",1,"Move credit","Move a plot.","Housing",400,
            List.of(new CommerceService.Benefit(HousingService.MOVE_CREDIT,OwnershipService.Kind.QUANTITY,1,false)));
        s.premium().register(credit);AtomicInteger wins=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(8)){var jobs=new ArrayList<Future<?>>();for(int n=0;n<8;n++){String id="click"+n;jobs.add(pool.submit(()->{try{s.premium().purchase(player,credit.id(),1,400,id);wins.incrementAndGet();}catch(DomainException e){assertEquals(DomainException.Code.INSUFFICIENT_BALANCE,e.code());}}));}for(var j:jobs)j.get();}
        assertEquals(1,wins.get());assertEquals(100,s.premium().balance(player).available());
    }
    @Test void refundsCannotMintCreditAndSpentRefundCreatesRecoverableDebt(){
        var purchase=topup("one");item(1,400,OwnershipService.Kind.QUANTITY);s.premium().purchase(player,"eternia:store/chair",1,400,"buy");
        s.commerce().reverse(purchase.id(),"refund1","Refund");s.commerce().reverse(purchase.id(),"refund2","Refund");topup("one");
        assertEquals(new PremiumService.Balance(0,400),s.premium().balance(player));topup("two");assertEquals(new PremiumService.Balance(100,0),s.premium().balance(player));
    }
    @Test void reversalBeforeDeliveryBlocksDelayedCredit(){s.commerce().reverseTebexTransaction("late","Refund");assertEquals("REVERSED",topup("late").state());assertEquals(0,s.premium().balance(player).available());}
    @Test void outdatedPriceAndDuplicateUnlockDoNotCharge(){
        topup("one");item(1,100,OwnershipService.Kind.UNLOCK);item(2,150,OwnershipService.Kind.UNLOCK);
        assertThrows(DomainException.class,()->s.premium().purchase(player,"eternia:store/chair",1,100,"old"));
        assertThrows(DomainException.class,()->s.premium().purchase(player,"eternia:store/chair",2,1,"tamper"));
        s.premium().purchase(player,"eternia:store/chair",2,150,"buy");assertThrows(DomainException.class,()->s.premium().purchase(player,"eternia:store/chair",2,150,"twice"));assertEquals(350,s.premium().balance(player).available());
    }
    @Test void purchasedGuildCharterCanBeRedeemedButAnOperatorGrantCannot(){
        var guild=s.guilds().create(player,"Test Guild","guild");topup("one");
        var charter=new PremiumService.Item("eternia:store/charter",1,"Guild Waygate","A guild travel unlock.","Guild charters",300,List.of(new CommerceService.Benefit("eternia:guild_voucher/teleporter",OwnershipService.Kind.QUANTITY,1,false)));
        s.premium().register(charter);s.premium().purchase(player,charter.id(),1,300,"charter");
        s.ownership().grant(new OwnershipService.GrantRequest("operator",Owner.player(player),"eternia:guild_voucher/teleporter",OwnershipService.Kind.QUANTITY,1,null));
        var vouchers=s.guildBenefits().available(player);assertEquals(1,vouchers.size());
        s.guildBenefits().redeem(player,guild.id(),vouchers.getFirst().grantId(),"donate");assertTrue(s.ownership().owns(Owner.guild(guild.id()),"eternia:convenience/teleporter"));
    }
}
