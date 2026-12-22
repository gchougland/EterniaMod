package com.hexvane.eterniamod.stats;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Which creatures count as elites, read from {@code Server/EterniaMod/Stats/elites.json}. The game has no elite flag, so
 * each elite lists the NPC roles whose death ends the fight, and the earlier phases that must not count.
 */
public final class EliteCatalog {
    public static final String RESOURCE = "Server/EterniaMod/Stats/elites.json";
    public record Elite(String id, String name, Set<String> roles, Set<String> phases) {
        public Elite { roles = Set.copyOf(roles); phases = Set.copyOf(phases); }
    }
    private final List<Elite> elites;
    private final Map<String, Elite> byRole = new HashMap<>();
    private final Set<String> phases = new HashSet<>();

    private EliteCatalog(List<Elite> elites) {
        this.elites = List.copyOf(elites);
        var ids = new HashSet<String>();
        for (var elite : elites) {
            if (!ids.add(elite.id())) throw new IllegalArgumentException("Elite " + elite.id() + " is listed twice");
            for (var role : elite.roles()) if (byRole.put(role, elite) != null) throw new IllegalArgumentException("Role " + role + " belongs to two elites");
            phases.addAll(elite.phases());
        }
        for (var role : phases) if (byRole.containsKey(role)) throw new IllegalArgumentException("Role " + role + " is both an elite and a phase");
    }

    public static EliteCatalog parse(Reader reader) {
        JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
        var elites = new ArrayList<Elite>();
        for (var element : root.getAsJsonArray("Elites")) {
            var json = element.getAsJsonObject();
            String id = json.get("Id").getAsString();
            if (!id.matches("[a-z0-9_]{1,48}")) throw new IllegalArgumentException("Elite id must be lower case letters, digits or underscores: " + id);
            var roles = BossCatalog.names(json, "Roles");
            if (roles.isEmpty()) throw new IllegalArgumentException("Elite " + id + " needs at least one role");
            elites.add(new Elite(id, json.get("Name").getAsString().strip(), roles, BossCatalog.names(json, "Phases")));
        }
        return new EliteCatalog(elites);
    }

    public static EliteCatalog load(ClassLoader loader) {
        try (InputStream in = loader.getResourceAsStream(RESOURCE)) {
            if (in == null) return new EliteCatalog(List.of());
            return parse(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public Optional<Elite> match(String role) { return role == null ? Optional.empty() : Optional.ofNullable(byRole.get(role)); }
    public boolean phase(String role) { return role != null && phases.contains(role); }
    public Collection<Elite> elites() { return elites; }
}
