package com.hexvane.eterniamod.housing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Function;

/** Administrators author world roles and protected road/portal columns; players cannot alter this registry. */
public final class HousingInfrastructure {
    public record Point(double x, double y, double z) {
        public Point { if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z))throw new IllegalArgumentException("Arrival coordinates must be finite"); }
    }
    /**
     * Most registered areas one world holds. A spline road registers one rectangle per row it covers, so a town's roads
     * need thousands; protection checks use {@link AreaIndex} so the count does not slow them down.
     */
    /** A town road is about 60 areas, so this is some 4,000 roads in one world. */
    public static final int MAX_AREAS = 250_000;
    /** The largest file read back at start. A save that would pass it is refused before anything is written. */
    static final int MAX_FILE_BYTES = 134_217_728;
    public enum AreaKind { ROAD, PORTAL }
    public record Area(AreaKind kind, PlotRect rect) {
        public Area { Objects.requireNonNull(kind); Objects.requireNonNull(rect); }
    }
    /**
     * One world's setup. {@code plotShape} and {@code lattice} are optional in the file: a world saved before hex
     * plots reads as {@link com.hexvane.eterniamod.hexplots.PlotShape#RECT} with no lattice. A hex world always has a
     * lattice. Use {@link #shape()} and {@link #hexLattice()} rather than the raw components.
     */
    public record WorldPlan(String role, List<PlotRect> roads, List<PlotRect> portals, Point arrival, boolean housingEnabled, Map<String,Area> areas, String description,
                            com.hexvane.eterniamod.hexplots.PlotShape plotShape, com.hexvane.eterniamod.hexplots.HexLattice lattice, String economyAge) {
        public WorldPlan(String role, List<PlotRect> roads, List<PlotRect> portals, Point arrival, boolean housingEnabled,
                         Map<String,Area> areas, String description, com.hexvane.eterniamod.hexplots.PlotShape plotShape,
                         com.hexvane.eterniamod.hexplots.HexLattice lattice) {
            this(role, roads, portals, arrival, housingEnabled, areas, description, plotShape, lattice, null);
        }
        public WorldPlan {
            if (economyAge != null && !Set.of("new", "tenured").contains(economyAge))
                throw new IllegalArgumentException("World economyAge must be new or tenured");
            if (plotShape == com.hexvane.eterniamod.hexplots.PlotShape.HEX && lattice == null) throw new IllegalArgumentException("A hex plot world needs a lattice");
            description = normalizeDescription(description);
            if (!Set.of("hub", "housing", "adventure").contains(role)) throw new IllegalArgumentException("Unknown world role: " + role);
            if (housingEnabled && role.equals("adventure")) throw new IllegalArgumentException("Housing cannot be enabled in an adventure world");
            roads = List.copyOf(Objects.requireNonNull(roads)); portals = List.copyOf(Objects.requireNonNull(portals));
            if(roads.size()+portals.size()>MAX_AREAS)throw new IllegalArgumentException("A world supports at most "+MAX_AREAS+" infrastructure areas");
            if(areas==null) {
                var migrated=new TreeMap<String,Area>();
                for(var kind:AreaKind.values())for(var rect:kind==AreaKind.ROAD?roads:portals) {
                    String base="legacy-"+kind.name().toLowerCase(Locale.ROOT)+"-"+UUID.nameUUIDFromBytes((kind+":"+rect).getBytes(StandardCharsets.UTF_8)).toString().substring(0,8);
                    String id=base;for(int suffix=2;migrated.containsKey(id);suffix++)id=base+"-"+suffix;
                    migrated.put(id,new Area(kind,rect));
                }
                areas=Map.copyOf(migrated);
            }else {
                areas=Map.copyOf(areas);
                areas.forEach((id,area)->{requireAreaId(id);Objects.requireNonNull(area);});
                if(!sameRectangles(roads,areas,AreaKind.ROAD)||!sameRectangles(portals,areas,AreaKind.PORTAL))throw new IllegalArgumentException("Named infrastructure areas do not match their road/portal rectangles");
            }
        }
        /** Version-one files without the optional flag retain their original world behavior. */
        public WorldPlan(String role, List<PlotRect> roads, List<PlotRect> portals, Point arrival) {
            this(role, roads, portals, arrival, false, null);
        }
        public WorldPlan(String role, List<PlotRect> roads, List<PlotRect> portals, Point arrival, boolean housingEnabled) { this(role,roads,portals,arrival,housingEnabled,null); }
        public WorldPlan(String role, List<PlotRect> roads, List<PlotRect> portals, Point arrival, boolean housingEnabled, Map<String,Area> areas) { this(role,roads,portals,arrival,housingEnabled,areas,""); }
        public WorldPlan(String role, List<PlotRect> roads, List<PlotRect> portals, Point arrival, boolean housingEnabled, Map<String,Area> areas, String description) { this(role,roads,portals,arrival,housingEnabled,areas,description,null,null); }
        public WorldPlan withRole(String role,boolean housing) { return new WorldPlan(role,roads,portals,arrival,housing,areas,description,plotShape,lattice,economyAge); }
        public WorldPlan withArrival(Point point) { return new WorldPlan(role,roads,portals,point,housingEnabled,areas,description,plotShape,lattice,economyAge); }
        public WorldPlan withDescription(String value) { return new WorldPlan(role,roads,portals,arrival,housingEnabled,areas,value,plotShape,lattice,economyAge); }
        /** How this world cuts plots; {@code RECT} for every world saved before hex plots. */
        public com.hexvane.eterniamod.hexplots.PlotShape shape() { return plotShape == null ? com.hexvane.eterniamod.hexplots.PlotShape.RECT : plotShape; }
        /** True when housing is on and plots here are hexagons. */
        public boolean hexPlots() { return supportsHousing() && shape() == com.hexvane.eterniamod.hexplots.PlotShape.HEX; }
        /** The world's lattice, present for every hex world and for rect worlds an admin has previewed one in. */
        public Optional<com.hexvane.eterniamod.hexplots.HexLattice> hexLattice() { return Optional.ofNullable(lattice); }
        /** Same plan with another plot shape and lattice. Admin setup refuses this while the world has claims. */
        public WorldPlan withPlots(com.hexvane.eterniamod.hexplots.PlotShape shape,com.hexvane.eterniamod.hexplots.HexLattice value) { return new WorldPlan(role,roads,portals,arrival,housingEnabled,areas,description,shape,value,economyAge); }
        /**
         * A world becoming a housing world for the first time gets hex plots on the default lattice. A plan that
         * already chose a shape (including an explicit {@code rect}) keeps it.
         */
        public WorldPlan withHousingDefaults(com.hexvane.eterniamod.hexplots.HexLattice defaultLattice) {
            if (!supportsHousing() || plotShape != null) return this;
            return withPlots(com.hexvane.eterniamod.hexplots.PlotShape.HEX, lattice != null ? lattice : Objects.requireNonNull(defaultLattice));
        }
        public static String normalizeDescription(String value) {
            if (value == null) return "";
            if (value.length() > 160 || value.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t'))
                throw new IllegalArgumentException("Keep the description within 160 characters.");
            return value.strip().replaceAll("\\s+", " ");
        }
        public WorldPlan withAreas(Map<String,Area> values) {
            var sorted=new TreeMap<>(values);
            return new WorldPlan(role,sorted.values().stream().filter(a->a.kind==AreaKind.ROAD).map(Area::rect).toList(),sorted.values().stream().filter(a->a.kind==AreaKind.PORTAL).map(Area::rect).toList(),arrival,housingEnabled,sorted,description,plotShape,lattice,economyAge);
        }
        public boolean supportsHousing() { return role.equals("housing") || housingEnabled; }
        /** A residential hub keeps public travel at its portals; distant homes still need their convenience unlock. */
        public boolean allowsPublicTravelFrom(PlotRect point) {
            return role.equals("hub") && !supportsHousing() || portals.stream().anyMatch(portal -> portal.gap(point) <= 5);
        }
    }
    public record FileData(int version, Map<String, WorldPlan> worlds, long revision) {
        public FileData(int version,Map<String,WorldPlan> worlds){this(version,worlds,0);}
    }
    public record Snapshot(long revision,Map<String,WorldPlan> worlds) {}
    private final Path file;
    private final Function<String,List<PlotRect>> guildRoads;
    private final ThreadLocal<RoadWrite> roadWrite = new ThreadLocal<>();
    private record RoadWrite(String world, PlotRect exactRect) {}
    private volatile Map<String, WorldPlan> worlds = Map.of();
    private long revision;
    private byte[] loadedHash;
    private static final Gson JSON = new GsonBuilder().create();
    public HousingInfrastructure(Path file) { this(file, com.hexvane.eterniamod.guildroads.GuildRoads::roadRects); }
    HousingInfrastructure(Path file, Function<String,List<PlotRect>> guildRoads) { this.file = file; this.guildRoads = Objects.requireNonNull(guildRoads); }
    public synchronized void load() throws IOException {
        if (!Files.exists(file)) { Files.createDirectories(file.getParent()); Files.writeString(file, JSON.toJson(new FileData(1, Map.of())), StandardOpenOption.CREATE_NEW); }
        byte[] bytes=readFile();FileData data=parse(bytes);
        worlds = Map.copyOf(data.worlds);revision=data.revision;loadedHash=hash(bytes);
    }
    public synchronized Snapshot snapshot(){return new Snapshot(revision,worlds);}
    /** Compare both the in-memory revision and disk bytes; external edits never get silently overwritten. */
    public synchronized void saveWorld(long expectedRevision,String name,WorldPlan plan) throws IOException {
        if(revision!=expectedRevision||loadedHash==null||!MessageDigest.isEqual(loadedHash,hash(readFile())))throw new IOException("Infrastructure changed since preview. Reload and review the change again.");
        var next=new TreeMap<>(worlds);next.put(name,Objects.requireNonNull(plan));
        byte[] bytes=JSON.toJson(new FileData(1,next,Math.addExact(revision,1))).getBytes(StandardCharsets.UTF_8);
        requireSize(bytes.length);
        FileData validated=parse(bytes);Path pending=file.resolveSibling(file.getFileName()+".pending-"+UUID.randomUUID());
        try {
            try(var channel=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
            }
            Files.move(pending,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(pending);}
        var previous=worlds.get(name);
        // Reparse the saved plan, but retain other worlds' immutable plans and their spatial indexes.
        next.put(name,validated.worlds.get(name));
        worlds=Map.copyOf(next);revision=validated.revision;loadedHash=hash(bytes);
        announceLandChange(name,previous,validated.worlds.get(name));
    }
    /**
     * Admin forget: removes a world's entry with the same revision and disk checks as {@link #saveWorld}. False when it
     * has none. Listeners hear that the whole world's land changed.
     */
    public synchronized boolean removeWorld(long expectedRevision,String name) throws IOException {
        if(!worlds.containsKey(name))return false;
        if(revision!=expectedRevision||loadedHash==null||!MessageDigest.isEqual(loadedHash,hash(readFile())))throw new IOException("Infrastructure changed since preview. Reload and review the change again.");
        var next=new TreeMap<>(worlds);next.remove(name);
        byte[] bytes=JSON.toJson(new FileData(1,next,Math.addExact(revision,1))).getBytes(StandardCharsets.UTF_8);
        requireSize(bytes.length);
        FileData validated=parse(bytes);Path pending=file.resolveSibling(file.getFileName()+".pending-"+UUID.randomUUID());
        try {
            try(var channel=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
            }
            Files.move(pending,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(pending);}
        worlds=Map.copyOf(next);revision=validated.revision;loadedHash=hash(bytes);indexes.remove(name);
        com.hexvane.eterniamod.hexplots.HexLandEvents.fire(name,Set.of(),com.hexvane.eterniamod.hexplots.HexLandEvents.Cause.LATTICE);
        return true;
    }
    /** Tells hex land listeners which street cells a setup change touched (or the whole world for a new grid). */
    private static void announceLandChange(String world,WorldPlan before,WorldPlan after) {
        if(after==null)return;
        if(before==null||before.shape()!=after.shape()||!Objects.equals(before.lattice(),after.lattice())) {
            if(after.lattice()!=null||before!=null&&before.lattice()!=null)com.hexvane.eterniamod.hexplots.HexLandEvents.fire(world,Set.of(),com.hexvane.eterniamod.hexplots.HexLandEvents.Cause.LATTICE);
            return;
        }
        if(after.lattice()==null||before.roads().equals(after.roads())&&before.portals().equals(after.portals()))return;
        var lattice=after.lattice();
        var old=com.hexvane.eterniamod.hexplots.HexClaimRules.streetCells(lattice,before.roads(),before.portals());
        var next=com.hexvane.eterniamod.hexplots.HexClaimRules.streetCells(lattice,after.roads(),after.portals());
        var changed=new HashSet<com.hexvane.eterniamod.hexplots.HexCoord>(old);changed.addAll(next);
        var same=new HashSet<>(old);same.retainAll(next);changed.removeAll(same);
        for(var cell:List.copyOf(changed))changed.addAll(cell.neighbors()); // frontage of neighbours changes too
        com.hexvane.eterniamod.hexplots.HexLandEvents.fire(world,changed,com.hexvane.eterniamod.hexplots.HexLandEvents.Cause.ROADS);
    }
    private byte[] readFile() throws IOException {
        if(Files.isSymbolicLink(file))throw new IOException("Unsafe infrastructure file");
        requireSize(Files.size(file));
        return Files.readAllBytes(file);
    }
    private static void requireSize(long bytes) throws IOException {
        if(bytes>MAX_FILE_BYTES)throw new IOException("The world setup file is full ("+bytes/1_048_576+" MB of "+MAX_FILE_BYTES/1_048_576+" MB). Remove some roads or areas first");
    }
    private static FileData parse(byte[] bytes) throws IOException {
        try {
            var data=JSON.fromJson(new String(bytes,StandardCharsets.UTF_8),FileData.class);
            if(data==null||data.version!=1||data.revision<0||data.worlds==null||data.worlds.size()>1024)throw new IllegalArgumentException("Invalid infrastructure schema");
            data.worlds.forEach((name,plan)->{if(name==null||name.isBlank()||name.length()>128||plan==null)throw new IllegalArgumentException("Invalid world infrastructure entry");});
            return data;
        }catch(RuntimeException failure){throw new IOException("Invalid housing infrastructure: "+failure.getMessage(),failure);}
    }
    private static byte[] hash(byte[] bytes){try{return MessageDigest.getInstance("SHA-256").digest(bytes);}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    public static void requireAreaId(String id){if(id==null||!id.matches("[a-z][a-z0-9_-]{0,47}"))throw new IllegalArgumentException("Area names use 1–48 lowercase letters, numbers, underscores or hyphens, starting with a letter");}
    private static boolean sameRectangles(List<PlotRect> rectangles,Map<String,Area> areas,AreaKind kind) {
        var remaining=new HashMap<PlotRect,Integer>();
        for(var rect:rectangles) remaining.merge(rect,1,Integer::sum);
        for(var area:areas.values()) {
            if(area.kind!=kind) continue;
            var count=remaining.get(area.rect);
            if(count==null) return false;
            if(count==1) remaining.remove(area.rect);
            else remaining.put(area.rect,count-1);
        }
        return remaining.isEmpty();
    }
    public Optional<WorldPlan> world(String name) { return Optional.ofNullable(worlds.get(name)); }
    private record Indexed(WorldPlan plan, AreaIndex index) {}
    private final java.util.concurrent.ConcurrentHashMap<String, Indexed> indexes = new java.util.concurrent.ConcurrentHashMap<>();
    /** The area index of a world's current plan, rebuilt when the plan changes. Null when the world is not set up. */
    public AreaIndex index(String world) {
        var plan = worlds.get(world);
        if (plan == null) return null;
        var cached = indexes.get(world);
        if (cached != null && cached.plan() == plan) return cached.index();
        var built = new Indexed(plan, new AreaIndex(plan.areas()));
        indexes.put(world, built);
        return built.index();
    }
    public Map<String, WorldPlan> worlds() { return worlds; }
    public boolean isHubOrHousing(String name) {
        return world(name).map(plan -> plan.role().equals("hub") || plan.role().equals("housing")).orElse(false);
    }
    /** Collection mounts work in every world set up here: the Hub, housing and adventure. Dungeons and other instances are not. */
    public boolean allowsMounts(String name) { return world(name).isPresent(); }
    public boolean isHousing(String world) { return world(world).map(WorldPlan::supportsHousing).orElse(false); }
    /** Claim anchors deliberately use WorldPlan.roads(), which contains only administrator-authored roads. */
    public List<PlotRect> structureRoads(String world) {
        var roads = new ArrayList<PlotRect>(world(world).map(WorldPlan::roads).orElse(List.of()));
        roads.addAll(guildRoads.apply(world));
        return List.copyOf(roads);
    }
    public boolean publicProtectedColumn(String world, int x, int z) {
        var index = index(world);
        return index != null && index.contains(x, z, null);
    }
    public boolean publicPortalColumn(String world, int x, int z) {
        var index = index(world);
        return index != null && index.contains(x, z, AreaKind.PORTAL);
    }
    public boolean protectedColumn(String world, int x, int z) {
        if (com.hexvane.eterniamod.setup.paving.RoadPaving.protectedColumn(world,x,z)) return true;
        if (com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingColumn(world,x,z)) return true;
        // A journalled spline write may restore only its own named road areas and exact cells.
        var index = index(world);
        if (index != null) for (var e : index.near(x, z))
            if (e.rect().contains(x,z) && (e.kind() == AreaKind.PORTAL || !com.hexvane.eterniamod.pathtool.SplineRoadTool.mayWriteArea(world,e.name(),x,z))) return true;
        RoadWrite scope = roadWrite.get();
        if (scope != null && scope.world.equals(world) && scope.exactRect.contains(x,z)) return false;
        var roads=guildRoads.apply(world);
        for(int i=0;i<roads.size();i++)if(roads.get(i).contains(x,z))return true;
        return false;
    }
    public boolean intersectsProtected(String world, PlotRect rect) {
        if (com.hexvane.eterniamod.setup.paving.RoadPaving.protectedRects(world).stream().anyMatch(rect::overlaps)) return true;
        if (com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world).stream().anyMatch(rect::overlaps)) return true;
        var index = index(world);
        if (index != null && index.overlaps(rect)) return true;
        RoadWrite scope = roadWrite.get();
        for (PlotRect road : guildRoads.apply(world)) {
            if (!road.overlaps(rect)) continue;
            if (scope == null || !scope.world.equals(world)) return true;
            var intersection = new PlotRect(Math.max(road.x(),rect.x()), Math.max(road.z(),rect.z()),
                Math.min(road.endX(),rect.endX())-Math.max(road.x(),rect.x()), Math.min(road.endZ(),rect.endZ())-Math.max(road.z(),rect.z()));
            if (!scope.exactRect.contains(intersection)) return true;
        }
        return false;
    }
    /**
     * Trusted guild-road journal adapter only, on the world thread after identity and public-road validation.
     * The exact segment may edit its own dynamic protection; public roads/portals remain protected.
     * The scope never changes the road list used for structure setbacks or public claim anchors.
     */
    public <T> T withGuildRoadWrite(String world, PlotRect exactRect, Callable<T> operation) throws Exception {
        Objects.requireNonNull(world); Objects.requireNonNull(exactRect); Objects.requireNonNull(operation);
        if ((exactRect.width()!=1 && exactRect.depth()!=1) || exactRect.area()>128) throw new IllegalArgumentException("Guild road write must be one straight segment of at most 128 cells");
        RoadWrite previous = roadWrite.get();
        roadWrite.set(new RoadWrite(world,exactRect));
        try { return operation.call(); }
        finally { if (previous == null) roadWrite.remove(); else roadWrite.set(previous); }
    }
}
