package com.hexvane.eterniamod.runtime;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TeleportAnswerTest {
    @Test void answeringOneSenderLeavesOtherPendingRequestsAlone() {
        var me = UUID.randomUUID();
        var mira = new TeleportRequests.Request(UUID.randomUUID(),"Mira",me,false,Instant.now());
        var rowan = new TeleportRequests.Request(UUID.randomUUID(),"Rowan",me,true,Instant.now());
        TeleportRequests.offer(mira);
        TeleportRequests.offer(rowan);
        assertNull(TeleportRequests.take(me,"SomeoneElse"));
        assertEquals(mira,TeleportRequests.take(me,"mIrA"));
        assertNull(TeleportRequests.take(me,"Mira"));
        assertEquals(rowan,TeleportRequests.take(me,null));
        assertNull(TeleportRequests.take(me,null));
    }
}
