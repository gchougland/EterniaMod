package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.GuildService;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GuildRoleChoicesTest {
    @Test void everyGrantableRoleAppearsOnceBeforeTheListWraps() {
        var work = Set.of(GuildService.BOOST_STATIONS);
        var roles = new ArrayList<GuildService.Role>();
        roles.add(new GuildService.Role("peer","Peer",10,work));
        roles.add(new GuildService.Role("collector","Collector",12,Set.of(GuildService.COLLECT_STATIONS)));
        for (int i=8;i>=0;i--) roles.add(new GuildService.Role("worker"+i,"Worker "+i,20,work));
        var seen = new LinkedHashSet<String>();
        for (int page=0;page<3;page++) {
            var choices = GuildRoleChoices.forMember(roles,10,work,page);
            assertEquals(3,choices.pages());
            assertEquals(page,choices.page());
            for (var role : choices.roles()) assertTrue(seen.add(role.id()));
        }
        assertEquals(List.of("worker0","worker1","worker2","worker3","worker4","worker5","worker6","worker7","worker8"),List.copyOf(seen));
        assertEquals(0,GuildRoleChoices.forMember(roles,10,work,3).page());
        assertTrue(GuildRoleChoices.forMember(roles,100,Set.of(),0).roles().isEmpty());
    }
}
