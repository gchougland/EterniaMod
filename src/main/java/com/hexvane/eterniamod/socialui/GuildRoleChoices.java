package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.domain.GuildService;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

record GuildRoleChoices(List<GuildService.Role> roles, int page, int pages) {
    static GuildRoleChoices forMember(List<GuildService.Role> roles, int rank, Set<String> capabilities, int requested) {
        var allowed = roles.stream().filter(role -> GuildService.mayGrant(rank, capabilities, role))
            .sorted(Comparator.comparingInt(GuildService.Role::rank).thenComparing(GuildService.Role::id)).toList();
        int perPage = 3;
        int pages = Math.max(1, Math.ceilDiv(allowed.size(), perPage));
        int page = Math.floorMod(requested, pages);
        return new GuildRoleChoices(allowed.subList(page * perPage, Math.min(allowed.size(), (page + 1) * perPage)), page, pages);
    }
}
