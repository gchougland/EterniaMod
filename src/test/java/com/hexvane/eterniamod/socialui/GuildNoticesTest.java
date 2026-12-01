package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.GuildService;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GuildNoticesTest {
    @Test void invitesAndRequestsReachOnlyPlayersWhoCanAnswer() {
        var services = new EterniaServices(new InMemoryStore());
        var guilds = services.guilds();
        UUID leader = UUID.randomUUID(), officer = UUID.randomUUID(), member = UUID.randomUUID(), applicant = UUID.randomUUID();
        Map.of(leader, "Aria", officer, "Bo", member, "Cass", applicant, "Dara")
            .forEach(services.accounts()::recordAuthenticatedLogin);
        var guild = guilds.create(leader, "Willow", "found");
        var profile = guilds.profile(guild.id()).orElseThrow();
        guilds.updateProfile(leader, "WIL", "", profile.banner(), GuildService.JoinRule.ASK);

        var delivered = new ArrayList<UUID>();
        String invite = GuildNotices.invite(services, leader, officer, (id, text) -> {
            delivered.add(id);
            assertTrue((text.inviter() + text.description()).contains("Aria invited you to join Willow"));
            assertFalse(guilds.invitations(id).isEmpty());
        });
        assertEquals(List.of(officer), delivered);
        assertFalse(GuildNotices.pending(services, officer).isEmpty());
        var button = (com.hexvane.eterniamod.chat.ChatLine.GuildInvite) GuildNotices.pending(services, officer).getFirst();
        assertEquals(invite, button.id());
        guilds.acceptInvite(officer, button.id());
        assertTrue(GuildNotices.pending(services, officer).isEmpty());
        assertEquals("Willow", guilds.takeJoinNotice(officer).orElseThrow());
        assertTrue(guilds.takeJoinNotice(officer).isEmpty());
        guilds.assignRole(leader, officer, "officer");
        guilds.acceptInvite(member, guilds.invite(leader, member));
        assertThrows(DomainException.class, () -> GuildNotices.invite(services, member, applicant, (id, text) -> fail()));

        delivered.clear();
        GuildNotices.requestJoin(services, applicant, guild.id(), (id, text) -> {
            delivered.add(id);
            assertTrue((text.inviter() + text.description()).contains("Dara asked to join Willow"));
            assertEquals(applicant, guilds.requests(id).getFirst().player());
        });
        assertEquals(2, delivered.size());
        assertTrue(delivered.containsAll(List.of(leader, officer)));
        GuildNotices.requestJoin(services, applicant, guild.id(), (id, text) -> fail("Duplicate request"));
        assertFalse(GuildNotices.pending(services, officer).isEmpty());
        assertTrue(GuildNotices.pending(services, member).isEmpty());
        assertTrue(guilds.takeJoinNotice(applicant).isEmpty());
        var approval = (com.hexvane.eterniamod.chat.ChatLine.GuildRequest) GuildNotices.pending(services, officer).getFirst();
        guilds.cancelRequest(applicant, guild.id());
        guilds.requestJoin(applicant, guild.id());
        assertThrows(DomainException.class, () -> guilds.answerRequest(officer, applicant, true, approval.guild(), approval.revision()));
        var current = (com.hexvane.eterniamod.chat.ChatLine.GuildRequest) GuildNotices.pending(services, officer).getFirst();
        assertTrue(guilds.answerRequest(officer, current.applicant(), true, current.guild(), current.revision()));
        assertEquals("Willow", guilds.takeJoinNotice(applicant).orElseThrow());
        assertTrue(guilds.takeJoinNotice(applicant).isEmpty());
        assertTrue(GuildNotices.pending(services, leader).isEmpty());
    }
}
