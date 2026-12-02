package com.hexvane.eterniamod.premium;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.runtime.GameplayContent;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class EclipseBundleTest {
    @Test void catalogAndCheckoutAgreeAcrossAllOwnershipCombinations(@TempDir Path data){
        var services=new EterniaServices(new InMemoryStore());
        GameplayContent.load(services,data);
        GameplayContent.load(services,data); // immutable revisions survive another startup
        var premium=services.premium();
        var listings=new HashMap<String,PremiumService.Item>();
        premium.listed().forEach(i->listings.put(i.id().substring("eternia:store/".length()),i));
        var set=listings.get("eclipse_court_set");
        var pieces=List.of(listings.get("eclipse_doublet"),listings.get("dawnfire_diadem"),listings.get("eclipse_court_trousers"));
        var hat=listings.get("starweaver_hat");
        assertEquals(500,hat.price());assertEquals(1500,pieces.stream().mapToLong(PremiumService.Item::price).sum());
        for(int mask=0;mask<8;mask++){
            var actor=UUID.randomUUID();var owner=Owner.player(actor);
            services.accounts().recordAuthenticatedLogin(actor,"Buyer"+mask);
            premium.creditLocalExample(actor,2000,"local-playground:bundle"+mask);
            var before=PremiumShopSnapshot.load(services,actor);
            assertEquals(1000,before.quote(set).price());
            long price=1000,savings=500;
            for(int n=0;n<3;n++)if((mask & (1<<n))!=0){
                var single=pieces.get(n);String id=single.benefits().getFirst().contentId();
                services.ownership().grant(new OwnershipService.GrantRequest("fixture:"+mask+":"+n,owner,id,OwnershipService.Kind.UNLOCK,1,null));
                price-=set.bundlePrices().get(id);savings-=single.price()-set.bundlePrices().get(id);
            }
            var snap=PremiumShopSnapshot.load(services,actor);var quote=snap.quote(set);
            assertEquals(price,quote.price());assertEquals(savings,snap.savings(set));
            if(mask!=0){
                assertThrows(DomainException.class,()->PremiumShopSnapshot.checkout(services,actor,set,"stale",before.quote(set)));
                assertEquals(2000,premium.balance(actor).available());
            }
            if(mask==7){assertTrue(snap.owned().contains(set.id()));continue;}
            var bought=PremiumShopSnapshot.checkout(services,actor,set,"confirm",quote);
            assertEquals(price,bought.order().crowns());assertEquals(2000-price,bought.snapshot().balance().available());
            assertTrue(bought.snapshot().owned().contains(set.id()));
            assertEquals(bought.order(),PremiumShopSnapshot.checkout(services,actor,set,"confirm",quote).order());
            for(var piece:pieces){
                assertTrue(bought.snapshot().owned().contains(piece.id()));
                assertEquals(1,services.ownership().grants(owner).stream().filter(g->g.contentId().equals(piece.benefits().getFirst().contentId())).count());
            }
            assertFalse(bought.snapshot().owned().contains(hat.id()));
            assertThrows(DomainException.class,()->PremiumShopSnapshot.checkout(services,actor,set,"again",quote));
            if(mask==0)assertTrue(PremiumShopSnapshot.checkout(services,actor,hat,"hat").snapshot().owned().contains(hat.id()));
        }
    }
}
