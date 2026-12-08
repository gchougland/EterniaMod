package com.hexvane.eterniamod.claimmap;

import static org.junit.jupiter.api.Assertions.*;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandEvents;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class ExpansionConfirmationTest {
    @Test void nearbyLandChangesKeepTheOfferAndConfirmSubmitsTheQuotedProductionHex() {
        var cell = new HexCoord(2, 3);
        var plot = UUID.randomUUID();
        var quote = new ClaimMapPage.ExpansionQuote(plot, cell, Role.PRODUCTION, 500);
        assertFalse(quote.invalidatedBy(new HexLandEvents.Change("housing", Set.of(new HexCoord(3, 3)), HexLandEvents.Cause.EXPAND)));
        assertTrue(quote.invalidatedBy(new HexLandEvents.Change("housing", Set.of(cell), HexLandEvents.Cause.CLAIM)));
        assertTrue(quote.invalidatedBy(new HexLandEvents.Change("housing", Set.of(), HexLandEvents.Cause.LATTICE)));
        var pending = new CompletableFuture<HexClaimCommits.Result>();
        var commits = HexClaimCommits.adapt((player, world, cells, kind, price) -> fail("Expected expansion"),
            (player, world, target, selected, maximum, role) -> {
                assertEquals(plot.toString(), target);
                assertEquals(cell, selected);
                assertEquals(500, maximum);
                assertEquals(Role.PRODUCTION, role);
                return pending;
            }, result -> result);
        var response = quote.submit(commits, null, null);
        assertFalse(response.isDone());
        pending.complete(null);
        assertTrue(response.isDone());
    }
}
