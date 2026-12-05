package com.hexvane.eterniamod.housing;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.FriendService;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
class HousingUseCapabilitiesTest {
    @Test void personalServicesStayPrivateEvenWhenTheOwnerSharesChests() {
        var services = new EterniaServices(new InMemoryStore());
        var owner = UUID.randomUUID();
        var friend = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(owner, "DeskOwner");
        services.accounts().recordAuthenticatedLogin(friend, "DeskFriend");
        services.friends().request(owner, friend);
        services.friends().accept(friend, owner);
        services.friends().share(owner, friend, Set.of(FriendService.Share.CHESTS));
        assertTrue(services.friends().allowsNow(owner, friend, "housing.container.open"));
        var plot = new HubPlotRecord();
        plot.setOwnerUuid(owner);
        assertTrue(HousingProtection.isServiceDecoration("Eternia_QA_Mailbox", null));
        assertTrue(HousingProtection.isServiceDecoration("*Mail", "Eternia_QA_Mailbox"));
        assertFalse(HousingProtection.isServiceDecoration("Chest", null));
        assertFalse(HousingProtection.requiresPersonalOwner(plot, owner));
        assertTrue(HousingProtection.requiresPersonalOwner(plot, friend));
        var guild = services.guilds().create(owner, "Desk Guild", "desk-guild");
        plot.setGuildOwnerUuid(guild.id());
        assertFalse(HousingProtection.requiresPersonalOwner(plot, friend));
        assertFalse(services.guilds().canNow(friend, guild.id(), "convenience.use"));
        services.guilds().acceptInvite(friend, services.guilds().invite(owner, friend));
        assertTrue(services.guilds().canNow(friend, guild.id(), "convenience.use"));
    }
    @Test void normalMemberServicesDoNotRequireUnrelatedStoragePermission() {
        assertEquals(Set.of("housing.door.use"),HousingUseCapabilities.required(false,false,false,true,false,false,Set.of("DoorInteraction")));
        assertEquals(Set.of("housing.bed.use"),HousingUseCapabilities.required(false,false,false,false,true,false,Set.of("BedInteraction")));
        assertEquals(Set.of("housing.bench.use"),HousingUseCapabilities.required(false,false,false,false,false,true,Set.of("OpenBenchPageInteraction")));
        assertEquals(Set.of("housing.visit"),HousingUseCapabilities.required(false,false,true,false,false,false,Set.of("EterniaHousingTool")));
    }
    @Test void ContainersAndUnknownOrMixedLedgerBehaviorRemainProtected() {
        assertEquals(Set.of("housing.container.open"),HousingUseCapabilities.required(true,false,true,true,true,true,Set.of("EterniaHousingTool","DoorInteraction")));
        assertEquals(Set.of("housing.container.open"),HousingUseCapabilities.required(false,false,true,false,false,false,Set.of("EterniaHousingTool","UnknownAction")));
        assertEquals(Set.of("housing.container.open"),HousingUseCapabilities.required(false,false,false,false,false,false,Set.of("UnknownAction")));
        assertEquals(Set.of("housing.bench.use","housing.container.open"),HousingUseCapabilities.required(false,true,false,false,false,true,Set.of("OpenProcessingBenchInteraction")));
    }
    @Test void onlyInventoryFreeKnownPortalReceivesThePublicServiceClassification() {
        assertEquals(Set.of(HousingUseCapabilities.PORTAL_SERVICE),HousingUseCapabilities.required(false,false,false,true,false,false,false,Set.of("EterniaHousingTool")));
        assertEquals(Set.of("housing.container.open"),HousingUseCapabilities.required(true,false,false,true,false,false,false,Set.of("EterniaHousingTool")));
        assertEquals(Set.of("housing.container.open"),HousingUseCapabilities.required(false,false,false,true,false,false,false,Set.of("EterniaHousingTool","UnknownAction")));
        assertEquals(Set.of("housing.container.open"),HousingUseCapabilities.required(false,false,false,false,false,false,false,Set.of("EterniaHousingTool")));
    }
}
