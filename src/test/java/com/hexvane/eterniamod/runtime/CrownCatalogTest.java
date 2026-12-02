package com.hexvane.eterniamod.runtime;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CrownCatalogTest {
    @Test void releasedCatalogLoadsAndDeliversEveryExample(@TempDir Path data){
        var s=new EterniaServices(new InMemoryStore());GameplayContent.load(s,data);
        assertTrue(s.premium().listed().size()>=10);
        boolean foundPass=false;int index=0;
        for(var item:s.premium().listed()){
            // Every listing is reviewed by a fresh buyer. Sets and singles intentionally overlap.
            UUID player=UUID.randomUUID();s.accounts().recordAuthenticatedLogin(player,"Buyer"+(++index));
            s.premium().creditLocalExample(player,50000,"local-playground:catalog:"+index);
            var order=s.premium().purchase(player,item.id(),item.revision(),item.price(),item.id());
            assertEquals(item.price(),order.crowns());
            if(PremiumService.seasonOf(item).orElse("").equals("eternia:foundations")){
                foundPass=true;assertTrue(s.seasons().progress(player).stream().anyMatch(v->v.id().equals("eternia:foundations")&&v.paid()));
            }
        }
        assertTrue(foundPass);
    }
}
