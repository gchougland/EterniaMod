package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class HousingService extends DomainSupport {
    public static final String MOVE_CREDIT="eternia:plot_move_credit";
    public enum State { CLAIMING, ACTIVE, MOVING, PACKED, RESTORING }
    public enum ClaimScope { PUBLIC, GUILD }
    /**
     * Where a property stands. Rectangle plots use the box; hex plots also carry {@code cells} (lattice id and cells,
     * saved as the row fields {@code lattice} and {@code cells}) and their box is always the bounds of the cells.
     */
    public record ClaimLocation(String worldId,int minX,int minZ,int width,int depth,ClaimScope scope,UUID guildId,boolean buildingPresent,PlotCells cells) {
        public ClaimLocation { text(worldId,"world id",160);require(width>0&&depth>0&&width<=1024&&depth<=1024,INVALID_INPUT,"Invalid claim dimensions");Objects.requireNonNull(scope);require(scope!=ClaimScope.GUILD||guildId!=null,INVALID_INPUT,"Guild claim requires a guild id");
            if(cells!=null){var box=cells.bounds();require(box.x()==minX&&box.z()==minZ&&box.width()==width&&box.depth()==depth,INVALID_INPUT,"Claim box must match its cells");} }
        public ClaimLocation(String worldId,int minX,int minZ,int width,int depth,ClaimScope scope,UUID guildId,boolean buildingPresent){this(worldId,minX,minZ,width,depth,scope,guildId,buildingPresent,null);}
        /** A hex plot location; the box is derived from the cells. */
        public static ClaimLocation ofCells(String worldId,PlotCells cells,ClaimScope scope,UUID guildId,boolean buildingPresent){var box=cells.bounds();return new ClaimLocation(worldId,box.x(),box.z(),box.width(),box.depth(),scope,guildId,buildingPresent,cells);}
        public boolean isHex(){return cells!=null;}
        public PlotRect box(){return new PlotRect(minX,minZ,width,depth);}
        /** True when column (x, z) belongs to this property: its cells for hex plots, its box otherwise. */
        public boolean containsColumn(int x,int z){return x>=minX&&z>=minZ&&(long)x<(long)minX+width&&(long)z<(long)minZ+depth&&(cells==null||cells.containsColumn(x,z));}
        /** Hex plots on one lattice overlap only by sharing a cell; anything else falls back to the boxes. */
        public boolean overlaps(ClaimLocation other){
            if(!worldId.equals(other.worldId)||!box().overlaps(other.box()))return false;
            if(cells!=null&&other.cells!=null&&cells.lattice().equals(other.cells.lattice()))return cells.asSet().stream().anyMatch(other.cells::contains);
            if(cells!=null&&other.cells==null)return cells.lattice().cellsTouching(other.box()).stream().anyMatch(cells::contains);
            if(cells==null&&other.cells!=null)return other.overlaps(this);
            return true;
        }
        /** Same place with new cells (expansion). */
        public ClaimLocation withCells(PlotCells next){return ofCells(worldId,next,scope,guildId,buildingPresent);}
    }
    public record Slot(Owner owner,UUID propertyId,State state,UUID operationId,long revision,String snapshotRef,UUID attachedGuild) {}
    private final OwnershipService ownership;private final JournalService journal;private final EconomyService economy;
    private final Supplier<List<TransactionalStore.Row>> reservedGround;
    private final java.util.function.Function<String,List<TransactionalStore.Row>> plotsByOwner;
    /** Parsed view of {@link #reservedGround}, rebuilt only when a housing row commits (the row list is replaced). */
    private volatile GroundView groundView=new GroundView(null,Map.of(),Map.of(),Map.of());
    private record GroundView(List<TransactionalStore.Row> source,Map<String,List<ClaimLocation>> byWorld,Map<String,Set<HexCoord>> reservedCells, Map<UUID,String> names) {}
    HousingService(com.hexvane.eterniamod.persistence.BatchedStore s,Clock c,Supplier<UUID> i,OwnershipService ownership,JournalService journal,EconomyService economy) {
        super(s,c,i);this.ownership=ownership;this.journal=journal;this.economy=Objects.requireNonNull(economy);reservedGround=s.committedRows("housing_slot");
        plotsByOwner=s.groupCommittedRows("housing_slot", HousingService::ownerKey);
    }
    /** World-thread protection check, including interrupted claims that have no native plot yet. No I/O. Cell exact for hex plots. */
    public boolean hasReservedGround(String world,int x,int z) {
        for(var location:ground().byWorld().getOrDefault(world,List.of()))if(location.containsColumn(x,z))return true;
        return false;
    }
    /**
     * Hex cells held by unfinished housing work in a world: claims and restores not yet active, and a cell an
     * expansion has paid for that the world has not applied yet. World thread safe, no I/O (committed rows only).
     * {@code HexLand} shows these as RESERVED.
     */
    /** {@link #slot}, from the committed housing rows kept in memory: no storage, any thread. */
    public Optional<Slot> slotNow(UUID propertyId){return committedSlotRow(propertyId).map(HousingService::slot);}
    public Optional<Property> propertyNow(UUID propertyId){return committedSlotRow(propertyId).map(HousingService::property);}

    private Optional<TransactionalStore.Row> committedSlotRow(UUID propertyId) {
        String key = propertyId.toString();
        var rows = reservedGround.get();
        int low = 0, high = rows.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            var row = rows.get(mid);
            int order = row.key().compareTo(key);
            if (order == 0) return Optional.of(row);
            if (order < 0) low = mid + 1;
            else high = mid - 1;
        }
        return Optional.empty();
    }

    /** Check one committed row before touching terrain. The refund transaction checks the revision again. */
    public HexClaimRules.Reason saleEligibilityNow(String world, UUID propertyId, Owner owner, long quotedRevision) {
        var row = committedSlotRow(propertyId).orElse(null);
        if (row == null || !ownerKey(row).equals(owner.key())) return HexClaimRules.Reason.NO_PLOT;
        if (!row.value("state").equals("ACTIVE") || !row.value("expansion").isEmpty()) return HexClaimRules.Reason.RECOVERY;
        if (!world.equals(row.value("world"))) return HexClaimRules.Reason.NO_PLOT;
        if (row.revision() != quotedRevision) return HexClaimRules.Reason.CHANGED;
        return HexClaimRules.Reason.SELL_ALLOWED;
    }
    /** Whether the owner holds any plot, packed or placed; the same answer as {@link #home} being present.
     * No I/O: read from the committed housing rows kept in memory. */
    public boolean hasPlot(Owner owner){return !plotsByOwner.apply(owner.key()).isEmpty();}
    public Set<HexCoord> reservedCells(String world){return ground().reservedCells().getOrDefault(world,Set.of());}
    private GroundView ground(){
        var rows=reservedGround.get();var view=groundView;if(view.source()==rows)return view;
        var byWorld=new HashMap<String,List<ClaimLocation>>();var reserved=new HashMap<String,Set<HexCoord>>();
        var names = new HashMap<UUID,String>();
        for(var row:rows){
            if (!row.value("plotName").isEmpty()) names.put(UUID.fromString(row.value("property")),row.value("plotName"));
            if(row.value("state").equals("PACKED")||row.value("world").isEmpty())continue;
            var location=location(row);
            byWorld.computeIfAbsent(location.worldId(),k->new ArrayList<>()).add(location);
            if(location.cells()==null)continue;
            if(!row.value("state").equals("ACTIVE"))reserved.computeIfAbsent(location.worldId(),k->new HashSet<>()).addAll(location.cells().asSet());
            else if(!row.value("expansionCell").isEmpty())reserved.computeIfAbsent(location.worldId(),k->new HashSet<>()).add(HexCoord.parse(row.value("expansionCell")));
        }
        var frozen=new HashMap<String,List<ClaimLocation>>();byWorld.forEach((k,v)->frozen.put(k,List.copyOf(v)));
        var frozenCells=new HashMap<String,Set<HexCoord>>();reserved.forEach((k,v)->frozenCells.put(k,Set.copyOf(v)));
        view=new GroundView(rows,Map.copyOf(frozen),Map.copyOf(frozenCells),Map.copyOf(names));groundView=view;return view;
    }
    /** Admin reset of a test world: deletes every saved home slot in {@code world}, whatever its state. Returns how many. */
    public int wipeWorld(String world) {
        return store.transaction(tx->{int count=0;for(var r:tx.scan("housing_slot"))if(r.value("world").equals(world)){tx.delete("housing_slot",r.key(),r.revision());count++;}return count;});
    }
    // ---------------------------------------------------------------------------------------------------------------
    // An owner may hold several plots (PlotRules). One housing_slot row per plot, keyed by the plot's id, with the owner
    // in the "owner" field and the time it was first claimed in "since". The oldest plot is the owner's home plot.
    // ---------------------------------------------------------------------------------------------------------------

    /** Every plot an owner holds, packed ones included, oldest first. */
    public List<Slot> slots(Owner owner){return store.transaction(tx->ownerRowsIn(tx,owner).stream().map(HousingService::slot).toList());}
    /** The owner's home plot: the oldest one standing in a world. Join at home, the Home Portal and the like use it. */
    public Optional<Slot> home(Owner owner){return store.transaction(tx->homeRowIn(tx,owner).map(HousingService::slot));}
    /** One plot by its id. */
    public Optional<Slot> slot(UUID propertyId){return store.transaction(tx->tx.find("housing_slot",propertyId.toString()).map(HousingService::slot));}
    public List<Slot> allSlots() { return store.transaction(tx->tx.scan("housing_slot").stream().map(HousingService::slot).toList()); }
    public record Property(Slot slot,ClaimLocation location,String name) {}

    /** Committed plot labels for map rendering without database reads. */
    public Map<UUID,String> plotNamesNow() { return ground().names(); }

    public void renamePersonalPlot(UUID actor, UUID propertyId, String expected, String requested) {
        require(requested != null, INVALID_INPUT, "Enter a plot name.");
        String name = requested.strip();
        require(name.isEmpty() || name.matches("[A-Za-z0-9][A-Za-z0-9 ]{0,14}[A-Za-z0-9]"),
            INVALID_INPUT,"Use 2 to 16 letters, numbers or spaces, or leave the name empty.");
        store.transaction(tx -> {
            var plot = row(tx,"housing_slot",propertyId.toString());
            require(Owner.player(actor).key().equals(ownerKey(plot)),FORBIDDEN,"You can only name your own plot.");
            require(plot.value("plotName").equals(expected),CONFLICT,"The name changed. Open My plots again.");
            if (!name.equals(expected)) save(tx,plot,"plotName",name);
            return null;
        });
    }

    /** Travel reads the committed plot snapshot, including claims made before players could choose a default. */
    public Optional<Property> travelHome(UUID player, Set<String> housingWorlds) {
        return travelHome(player, housingWorlds, null);
    }

    public Optional<Property> travelHome(UUID player, Set<String> housingWorlds, UUID selectedPlot) {
        String owner = Owner.player(player).key();
        return plotsByOwner.apply(owner).stream()
            .filter(row -> row.value("state").equals("ACTIVE") && housingWorlds.contains(row.value("world")))
            .filter(row -> selectedPlot == null || row.value("property").equals(selectedPlot.toString()))
            .min(Comparator.comparing((TransactionalStore.Row row) -> !row.value("travelHome").equals("true"))
                .thenComparingLong(row -> row.value("since").isEmpty() ? 0 : Long.parseLong(row.value("since")))
                .thenComparing(row -> row.value("property")))
            .map(HousingService::property);
    }

    public boolean setTravelHome(UUID player, UUID propertyId, Set<String> housingWorlds) {
        return store.transaction(tx -> {
            var rows = ownerRowsIn(tx, Owner.player(player));
            boolean eligible = rows.stream().anyMatch(row -> row.value("property").equals(propertyId.toString())
                && row.value("state").equals("ACTIVE") && housingWorlds.contains(row.value("world")));
            if (!eligible) return false;
            for (var row : rows) {
                boolean selected = row.value("property").equals(propertyId.toString());
                if (selected == row.value("travelHome").equals("true")) continue;
                var data = new TreeMap<>(row.fields());
                if (selected) data.put("travelHome", "true");
                else data.remove("travelHome");
                tx.save(row.namespace(), row.key(), row.revision(), data);
            }
            return true;
        });
    }
    /** The owner's home plot with where it stands (null location while packed). */
    public Optional<Property> homeProperty(Owner owner){return store.transaction(tx->homeRowIn(tx,owner).map(HousingService::property));}
    /** Journal Home uses the travel destination, or the owner's normal home when there is no travel destination. */
    public Optional<Property> journalHome(Owner owner, Set<String> housingWorlds) {
        if (owner.kind() == Owner.Kind.PLAYER) {
            var destination = travelHome(owner.id(), housingWorlds);
            if (destination.isPresent()) return destination;
        }
        return homeRow(plotsByOwner.apply(owner.key()), owner).map(HousingService::property);
    }
    /** One plot with where it stands. */
    public Optional<Property> property(UUID propertyId){return store.transaction(tx->tx.find("housing_slot",propertyId.toString()).map(HousingService::property));}
    /** Every plot an owner holds with where each stands, oldest first. */
    public List<Property> properties(Owner owner){return store.transaction(tx->ownerRowsIn(tx,owner).stream().map(HousingService::property).toList());}
    /** Directory display only. Mutations continue to check the current slot inside their transaction. */
    public List<Property> propertiesNow(Owner owner) {
        return plotsByOwner.apply(owner.key()).stream().sorted(OLDEST_PLOT).map(HousingService::property).toList();
    }
    /** Current world reservations, including unfinished operations with no native plot yet. */
    public List<Property> reservedPropertiesNow(String world) {
        return reservedGround.get().stream()
            .filter(row -> world.equals(row.value("world")) && !row.value("state").equals("PACKED"))
            .map(HousingService::property).toList();
    }
    public List<Property> properties(){return store.transaction(tx->tx.scan("housing_slot").stream().map(HousingService::property).toList());}
    /** Look up the current plot for a claim or move from committed housing rows, without opening storage. */
    private Optional<TransactionalStore.Row> operationRowNow(UUID operationId) {
        String operation = operationId.toString();
        return reservedGround.get().stream().filter(row -> operation.equals(row.value("operation"))).findFirst();
    }
    public Optional<UUID> hexPropertyIdForOperationNow(UUID operationId) {
        return operationRowNow(operationId).filter(row -> !row.value("world").isEmpty() && !row.value("cells").isEmpty())
            .map(row -> UUID.fromString(row.value("property")));
    }
    public Optional<Slot> byOperationNow(Owner owner, UUID operationId) {
        return operationRowNow(operationId).filter(row -> owner.key().equals(ownerKey(row))).map(HousingService::slot);
    }
    /** Where the owner's home plot stands, when it stands anywhere. */
    public Optional<ClaimLocation> homeLocation(Owner owner) { return store.transaction(tx->ownerRowsIn(tx,owner).stream().filter(r->!r.value("world").isEmpty()).findFirst().map(HousingService::location)); }
    /** The owner's plot that operation {@code operationId} works on (a move, pack or restore). */
    public Optional<Slot> byOperation(Owner owner,UUID operationId){return slots(owner).stream().filter(s->s.operationId().equals(operationId)).findFirst();}
    /** The owner's oldest packed plot, the one the next claim sets down again. */
    public Optional<Slot> packed(Owner owner){return packedSlot(slots(owner), null);}
    /** Destination previews use the same oldest packed plot as the claim, from one committed snapshot. */
    public Optional<Property> packedPropertyNow(Owner owner) {
        String key = owner.key();
        return plotsByOwner.apply(key).stream().filter(row -> row.value("state").equals("PACKED"))
            .min(OLDEST_PLOT).map(HousingService::property);
    }
    public static Optional<Slot> packedSlot(List<Slot> slots, UUID operation) {
        return slots.stream().filter(s -> s.state() == State.PACKED && (operation == null || operation.equals(s.operationId()))).findFirst();}
    /** What one hexagon of a plot was bought for (0 for a free one): what selling it gives back. */
    /** One read supplies every refund shown while a player explores this plot on the sale map. */
    public record SaleQuote(long revision, Map<HexCoord,Long> prices) {}
    public Map<HexCoord,Long> salePrices(UUID propertyId) { return saleQuote(propertyId).prices(); }
    public SaleQuote saleQuote(UUID propertyId) {
        return store.transaction(tx -> {
            var row = tx.find("housing_slot", propertyId.toString()).orElse(null);
            if (row == null || !row.value("state").equals("ACTIVE") || row.value("cells").isEmpty()) return new SaleQuote(-1,Map.of());
            var prices = new HashMap<HexCoord,Long>();
            for (var cell : location(row).cells().cells()) prices.put(cell, paidFor(row.value("paid"), cell));
            return new SaleQuote(row.revision(),Map.copyOf(prices));
        });
    }
    public long paidPrice(UUID propertyId,HexCoord cell){return store.transaction(tx->tx.find("housing_slot",propertyId.toString()).map(r->paidFor(r.value("paid"),cell)).orElse(0L));}
    /** How many plots the owner holds, packed ones included. */
    public int plotCount(Owner owner){return store.transaction(tx->ownerRowsIn(tx,owner).size());}

    /** The owner's rows, oldest first. Other domain services read homes through this. */
    static List<TransactionalStore.Row> ownerRowsIn(TransactionalStore.Transaction tx,Owner owner){
        var out=new ArrayList<TransactionalStore.Row>();
        for(var r:tx.scan("housing_slot"))if(ownerKey(r).equals(owner.key()))out.add(r);
        out.sort(OLDEST_PLOT);
        return out;
    }
    private static final Comparator<TransactionalStore.Row> OLDEST_PLOT = Comparator
        .comparingLong((TransactionalStore.Row row) -> row.value("since").isEmpty() ? 0L : Long.parseLong(row.value("since")))
        .thenComparing(row -> row.value("property"));
    /** The home plot: the oldest one standing in a world, else the oldest at all. */
    /** When a new plot of this owner counts as claimed: now, and always after their newest plot, so "oldest" is clear. */
    private long nextSince(TransactionalStore.Transaction tx,Owner owner){
        long newest=0;for(var r:ownerRowsIn(tx,owner))if(!r.value("since").isEmpty())newest=Math.max(newest,Long.parseLong(r.value("since")));
        return Math.max(clock.millis(),newest+1);
    }
    static Optional<TransactionalStore.Row> homeRowIn(TransactionalStore.Transaction tx,Owner owner){
        return homeRow(tx.scan("housing_slot"), owner);
    }
    private static Optional<TransactionalStore.Row> homeRow(List<TransactionalStore.Row> rows, Owner owner) {
        String key = owner.key();
        return rows.stream().filter(r -> ownerKey(r).equals(key))
            .min(Comparator.comparing((TransactionalStore.Row r) -> !r.value("state").equals("ACTIVE") || r.value("world").isEmpty())
                .thenComparingLong(r -> r.value("since").isEmpty() ? 0 : Long.parseLong(r.value("since")))
                .thenComparing(r -> r.value("property")));
    }
    private static Property property(TransactionalStore.Row r){return new Property(slot(r),r.value("world").isEmpty()?null:location(r),r.value("plotName"));}
    /** Who owns a plot row; other domain services use this instead of reading the row's key. */
    static Owner ownerOf(TransactionalStore.Row r){return Owner.parse(ownerKey(r));}
    /** The owner of a row: its field, or (rows saved before plots were keyed by id) its key. */
    private static String ownerKey(TransactionalStore.Row r){return r.value("owner").isEmpty()?r.key():r.value("owner");}

    /**
     * Rows saved when each owner had one plot were keyed by the owner. Rewrites them keyed by plot, keeping every field,
     * once at start. Returns how many moved.
     */
    public int migrateToPlotKeys(){
        return store.transaction(tx->{int moved=0;
            for(var r:tx.scan("housing_slot")){
                if(!r.value("owner").isEmpty()||r.key().equals(r.value("property")))continue;
                var data=new TreeMap<>(r.fields());data.put("owner",r.key());data.putIfAbsent("since","0");
                if(tx.find("housing_slot",r.value("property")).isEmpty())tx.save("housing_slot",r.value("property"),0,data);
                tx.delete("housing_slot",r.key(),r.revision());moved++;
            }
            return moved;});
    }
    /** Called only after native geometry/anchor checks; durable uniqueness is enforced here. */
    public Slot beginClaim(Owner owner,UUID propertyId,UUID operationId,UUID attachedGuild) {
        return beginClaim(owner,propertyId,operationId,attachedGuild,null);
    }
    public Slot beginClaim(Owner owner,UUID propertyId,UUID operationId,UUID attachedGuild,ClaimLocation location) {
        return store.transaction(tx->{
            var existing=tx.find("housing_slot",propertyId.toString());
            if(existing.isPresent()) { var r=existing.get();require(ownerKey(r).equals(owner.key())&&r.value("operation").equals(operationId.toString())&&r.value("state").equals("CLAIMING")&&Objects.equals(slot(r).attachedGuild(),attachedGuild)&&Objects.equals(r.value("world").isEmpty()?null:location(r),location),CONFLICT,"Owner already has a housing slot or claim arguments changed");return slot(r); }
            var tier=PlotRules.current().tier(owner.kind()==Owner.Kind.GUILD);var held=ownerRowsIn(tx,owner);
            require(held.stream().noneMatch(h->h.value("state").equals("PACKED")),CONFLICT,"Owner has a packed plot to set down first");
            require(held.size()<tier.maxPlots(),CONFLICT,"Owner already holds the most plots allowed");
            if(attachedGuild!=null) { require(owner.kind()==Owner.Kind.PLAYER,INVALID_INPUT,"Only player homes attach to guilds");GuildService.requireMember(tx,owner.id(),attachedGuild); }
            if(location!=null) {
                require(Objects.equals(attachedGuild,location.guildId())||owner.kind()==Owner.Kind.GUILD&&owner.id().equals(location.guildId()),INVALID_INPUT,"Claim guild differs from housing owner/attachment");
                for(var other:tx.scan("housing_slot"))if(!other.value("state").equals("PACKED")&&other.value("world").equals(location.worldId())) {
                    require(!location.overlaps(location(other)),CONFLICT,"Another claim occupies the location");
                }
            }
            journal.prepareIn(tx,operationId,"CLAIM",owner,propertyId.toString());
            var data=fields("property",propertyId,"owner",owner.key(),"since",nextSince(tx,owner),"state",State.CLAIMING,"operation",operationId,"snapshotRef","","moveReservation","","attachedGuild",attachedGuild);
            if(location!=null)data.putAll(locationFields(location));
            return slot(tx.save("housing_slot",propertyId.toString(),0,data));
        });
    }
    /** The world rejected this fresh rectangle before adding its projection. Never release an applied or paid hex claim. */
    public void cancelUnpublishedRectangle(UUID property, UUID operation) {
        store.transaction(tx -> {
            var slot = matching(tx,property,operation);
            var op = row(tx,"operation",operation.toString());
            require("CLAIMING".equals(slot.value("state")) && !slot.value("world").isEmpty() && slot.value("cells").isEmpty()
                && "CLAIM".equals(op.value("kind")) && "PREPARED".equals(op.value("state"))
                && property.toString().equals(op.value("detail")), CONFLICT,"Claim is no longer awaiting placement");
            journal.advanceIn(tx,operation,op.revision(),JournalService.State.CANCELLED);
            tx.delete(slot.namespace(),slot.key(),slot.revision());
            return null;
        });
    }
    public Slot beginRelocation(UUID propertyId,UUID operationId,boolean forced) {return beginRelocation(propertyId,operationId,forced,false);}
    /** {@code free}: an ordinary move by the owner that staff made free of move credits for now. */
    public Slot beginRelocation(UUID propertyId,UUID operationId,boolean forced,boolean free) {
        return store.transaction(tx->{var r=row(tx,"housing_slot",propertyId.toString());Owner owner=Owner.parse(ownerKey(r));
            if(r.value("operation").equals(operationId.toString())&&Set.of("MOVING","PACKED","RESTORING").contains(r.value("state")))return slot(r);
            require(r.value("state").equals("ACTIVE"),INVALID_STATE,"Property is already in an operation");
            require(r.value("expansion").isEmpty(),INVALID_STATE,"A new hexagon is still being added to this plot");
            String reservation=forced||free?"":ownership.reserveIn(tx,owner,MOVE_CREDIT,1,"move:"+operationId).id();
            journal.prepareIn(tx,operationId,forced?"FORCED_RETURN":"MOVE",owner,r.value("property"));
            return slot(save(tx,r,"state",State.MOVING,"operation",operationId,"moveReservation",reservation));
        });
    }
    /** After the adapter captured a verified snapshot and removed/restored source terrain. */
    public Slot acknowledgePacked(UUID propertyId,UUID operationId) {
        return store.transaction(tx->{var r=matching(tx,propertyId,operationId);if(r.value("state").equals("PACKED"))return slot(r);
            require(r.value("state").equals("MOVING"),INVALID_STATE,"Property is not moving");var op=row(tx,"operation",operationId.toString());
            require(op.value("state").equals("WORLD_APPLIED")&&!op.value("snapshotHash").isEmpty(),INVALID_STATE,"Durable snapshot and world acknowledgement required");
            journal.advanceIn(tx,operationId,op.revision(),JournalService.State.PACKED);
            return slot(save(tx,r,"state",State.PACKED,"snapshotRef",op.value("snapshotRef")));
        });
    }
    /**
     * Guild plots paid for with an Eternal guild plot voucher that was taken back (the rank ended before it was kept
     * for good). {@code owed} names the player; while the plot is still out, the pack worker puts it away. Setting it
     * down again pays for it like a new guild plot ({@link #beginRestore(UUID,UUID,UUID)}).
     */
    public static final String OWED="owed",VOUCHER_RESERVATION="voucherReservation";
    public List<Slot> owedToPack(){return store.transaction(tx->tx.scan("housing_slot").stream().filter(r->!r.value(OWED).isEmpty()&&r.value("state").equals("ACTIVE")).map(HousingService::slot).toList());}
    public boolean owed(UUID propertyId){return store.transaction(tx->tx.find("housing_slot",propertyId.toString()).map(r->!r.value(OWED).isEmpty()).orElse(false));}
    /** As {@link #beginRestore(UUID,UUID)}; an owed guild plot is paid for first by {@code actor}: their guild plot voucher, else the guild's Crowns. */
    public Slot beginRestore(UUID propertyId,UUID operationId,UUID actor) {
        return beginRestoreIn(propertyId,operationId,actor,null);
    }

    /** Reserve a specific destination and pay any outstanding guild plot cost in the same commit. */
    public Slot reserveRestore(UUID propertyId,UUID operationId,UUID actor,ClaimLocation destination) {
        return beginRestoreIn(propertyId,operationId,actor,Objects.requireNonNull(destination));
    }

    private Slot beginRestoreIn(UUID propertyId,UUID operationId,UUID actor,ClaimLocation destination) {
        return store.transaction(tx->{var r=matching(tx,propertyId,operationId);
            Owner owner=Owner.parse(ownerKey(r));
            require(actor!=null,FORBIDDEN,"Owner permission required");
            if (owner.kind()==Owner.Kind.GUILD) GuildService.requireCapability(tx,actor,owner.id(),"housing.claim");
            else require(owner.id().equals(actor),FORBIDDEN,"Owner permission required");
            require(r.value("state").equals("PACKED"),INVALID_STATE,"Property is not packed");
            if(destination!=null && destination.cells()!=null && owner.kind()==Owner.Kind.GUILD){int needed=HexPlotSettings.current().guildEstateMembers();require(GuildService.enoughForEstate(tx,owner.id(),needed),FORBIDDEN,"Your guild needs "+needed+" members to place guild hexagons.");}
            var data=destination==null?changed(r):restoreLocationFields(tx,r,destination);
            data.put("state",State.RESTORING.name());
            if(!r.value(OWED).isEmpty()) {
                String spent=spendVoucherIn(tx,Owner.player(actor),RankRewards.GUILD_PLOT,"owed-restore:"+operationId);
                if(spent==null) {
                    long crowns=PlotRules.current().tier(owner.kind()==Owner.Kind.GUILD).extraPlotCrowns();
                    if(crowns>0) {
                        GuildCrownService.requireSpenderIn(tx,owner,actor);
                        require(GuildCrownService.availableIn(tx,owner)>=crowns,INSUFFICIENT_BALANCE,"This guild plot was free with an Eternal rank that ended before three months. Setting it down again costs a guild plot voucher or "+crowns+" guild Crowns.");
                        GuildCrownService.spendIn(tx,owner,actor,crowns,"owed-restore:"+operationId);
                    }
                }
                data.put(OWED,"");
                data.put(VOUCHER_RESERVATION,spent==null?"":spent);
            }
            return slot(tx.save(r.namespace(),r.key(),r.revision(),data));});
    }
    public Slot beginRestore(UUID propertyId,UUID operationId) { return store.transaction(tx->{var r=matching(tx,propertyId,operationId);
        require(r.value("state").equals("PACKED"),INVALID_STATE,"Property is not packed");return slot(save(tx,r,"state",State.RESTORING));}); }
    /** A set down that did not finish, once none of it is left in the world: the plot is packed again, ready to place. */
    public Slot returnRestoreToPacked(UUID propertyId,UUID operationId) {
        return store.transaction(tx->{var r=matching(tx,propertyId,operationId);if(r.value("state").equals("PACKED"))return slot(r);
            require(r.value("state").equals("RESTORING"),INVALID_STATE,"Property is not being set down");
            var op=row(tx,"operation",operationId.toString());
            if(!op.value("state").equals("PACKED"))journal.advanceIn(tx,operationId,op.revision(),JournalService.State.PACKED);
            return slot(save(tx,r,"state",State.PACKED));
        });
    }
    public Slot updateRestoreLocation(UUID propertyId,UUID operationId,ClaimLocation destination) {
        Objects.requireNonNull(destination);return store.transaction(tx->{var r=matching(tx,propertyId,operationId);require(r.value("state").equals("RESTORING"),INVALID_STATE,"Restore must be started before destination reservation");
            return slot(tx.save(r.namespace(),r.key(),r.revision(),restoreLocationFields(tx,r,destination)));});
    }
    private static Map<String,String> restoreLocationFields(TransactionalStore.Transaction tx,TransactionalStore.Row r,ClaimLocation destination) {
        Owner owner=Owner.parse(ownerKey(r));
        if(destination.guildId()!=null&&owner.kind()==Owner.Kind.PLAYER)GuildService.requireMember(tx,owner.id(),destination.guildId());
        for(var other:tx.scan("housing_slot"))if(!other.key().equals(r.key())&&!other.value("state").equals("PACKED")&&other.value("world").equals(destination.worldId())) {
            require(!destination.overlaps(location(other)),CONFLICT,"Destination overlaps another property");
        }
        var data=changed(r,"attachedGuild",owner.kind()==Owner.Kind.PLAYER?destination.guildId():null,"paid",movedPaid(r,destination));
        data.putAll(locationFields(destination));
        return data;
    }
    public Slot updateBuildingPresent(UUID propertyId,boolean present) { return store.transaction(tx->{var r=row(tx,"housing_slot",propertyId.toString());require(r.value("state").equals("ACTIVE"),CONFLICT,"Active property changed");return slot(save(tx,r,"buildingPresent",present));}); }
    /** Adapter has verified no terrain/native mutation occurred. Recovery-required operations cannot cancel here. */
    public Slot cancelRelocationBeforeMutation(UUID propertyId,UUID operationId) {return store.transaction(tx->{var r=matching(tx,propertyId,operationId);var op=row(tx,"operation",operationId.toString());
        if(r.value("state").equals("ACTIVE")&&op.value("state").equals("CANCELLED"))return slot(r);
        require(r.value("state").equals("MOVING")&&Set.of("PREPARED","SNAPSHOT_READY").contains(op.value("state")),INVALID_STATE,"Cannot cancel after mutation or uncertain recovery");
        if(!r.value("moveReservation").isEmpty())ownership.finishReservationIn(tx,r.value("moveReservation"),false);
        journal.advanceIn(tx,operationId,op.revision(),JournalService.State.CANCELLED);return slot(save(tx,r,"state",State.ACTIVE,"moveReservation",""));});}
    /** Acknowledges verified final world state; never performs or pretends to perform terrain writes. */
    public Slot activate(UUID propertyId,UUID operationId) {
        return store.transaction(tx->{var r=matching(tx,propertyId,operationId);if(r.value("state").equals("ACTIVE"))return slot(r);
            require(Set.of("CLAIMING","MOVING","RESTORING").contains(r.value("state")),INVALID_STATE,"Property cannot activate");
            var op=row(tx,"operation",operationId.toString());require(op.value("state").equals("WORLD_APPLIED"),INVALID_STATE,"World adapter has not acknowledged completion");
            if(!r.value("state").equals("CLAIMING"))require(!op.value("snapshotHash").isEmpty(),INVALID_STATE,"Relocation requires verified recovery snapshot");
            if(!r.value("moveReservation").isEmpty())ownership.finishReservationIn(tx,r.value("moveReservation"),true);
            journal.advanceIn(tx,operationId,op.revision(),JournalService.State.COMPLETED);
            return slot(save(tx,r,"state",State.ACTIVE,"moveReservation",""));
        });
    }
    // ---------------------------------------------------------------------------------------------------------------
    // Hex plots. Rules are HexClaimRules; land ownership is read from the housing rows inside the same transaction, so
    // two claims or expansions racing for one cell can never both commit. Street and blocked cells come from the
    // caller (world infrastructure is not domain data): pass a fresh HexContext built on the world thread.
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * World facts a hex commit needs that the domain store does not hold: the lattice, public street cells, cells
     * blocked by unfinished road work or guild roads, and the tuning data. Build it with {@code HexLand.context(...)}.
     */
    public record HexContext(HexLattice lattice,Set<HexCoord> street,Set<HexCoord> blocked,HexPlotSettings settings) {
        public HexContext{Objects.requireNonNull(lattice);street=Set.copyOf(street);blocked=blocked==null?Set.of():Set.copyOf(blocked);Objects.requireNonNull(settings);}
    }
    /**
     * Result of a hex claim or expansion. When {@code result} is not valid nothing was saved or charged; show the
     * player {@code result.reason().langKey()}. When valid, {@code slot} is the saved row, {@code cells} the plot's
     * cells after the change and {@code charged} the coins taken (0 for a replay of an already saved operation).
     */
    public record HexOutcome(HexClaimRules.Result result,Slot slot,PlotCells cells,long charged,String world) {
        public boolean ok(){return result.valid();}
        static HexOutcome rejected(HexClaimRules.Result result){return new HexOutcome(result,null,null,0,null);}
        static HexOutcome rejected(HexClaimRules.Reason reason){return rejected(HexClaimRules.Result.of(reason));}
    }
    /** A paid expansion the world has not applied yet (see {@link #completeExpansion}). */
    public record PendingExpansion(Owner owner,UUID propertyId,UUID operationId,HexCoord cell,ClaimLocation location,String roles) {}

    /**
     * Reserves a new hex plot: validates {@code location.cells()} with {@link HexClaimRules#claim} against every
     * housing row in the world inside this transaction, charges {@code settings.claimCoins()} to {@code payer} when
     * above zero, journals a CLAIM operation and saves the row as CLAIMING (exactly like {@link #beginClaim}). The
     * native adapter then adds the plot projection ({@code HubPlotFootprint.forCells}), advances the journal to
     * WORLD_APPLIED and calls {@link #activate}; {@code NativeClaimCoordinator.recoverClaims} finishes it after a crash.
     * Replaying the same operation id with the same arguments returns the saved slot without charging again.
     */
    public HexOutcome claimCells(Owner owner,UUID propertyId,UUID operationId,UUID attachedGuild,ClaimLocation location,HexClaimRules.Candidate candidate,HexContext context,Owner payer) {
        return claimCells(owner,propertyId,operationId,attachedGuild,location,candidate,context,payer,payer==null||payer.kind()!=Owner.Kind.PLAYER?null:payer.id());
    }

    /**
     * As above. An owner may hold up to {@link PlotRules.Tier#maxPlots()} plots; every plot after the first costs
     * {@link PlotRules#plotPrice}, paid by {@code payer}: a player's own Crowns, or a guild's, which {@code actor} must
     * hold the spend permission for.
     */
    public HexOutcome claimCells(Owner owner,UUID propertyId,UUID operationId,UUID attachedGuild,ClaimLocation location,HexClaimRules.Candidate candidate,HexContext context,Owner payer,UUID actor) {
        return claimCells(owner,propertyId,operationId,attachedGuild,location,candidate,context,payer,actor,Long.MAX_VALUE);
    }
    public HexOutcome claimCells(Owner owner,UUID propertyId,UUID operationId,UUID attachedGuild,ClaimLocation location,HexClaimRules.Candidate candidate,HexContext context,Owner payer,UUID actor,long maxCrowns) {
        require(maxCrowns>=0,INVALID_INPUT,"A confirmed price is required.");
        Objects.requireNonNull(location);Objects.requireNonNull(candidate);Objects.requireNonNull(context);
        require(location.cells()!=null,INVALID_INPUT,"Hex claim needs cells");
        if(!location.cells().lattice().equals(context.lattice()))return HexOutcome.rejected(HexClaimRules.Reason.CHANGED);
        var outcome=store.transaction(tx->{
            var existing=tx.find("housing_slot",propertyId.toString());
            if(existing.isPresent()) {
                var r=existing.get();
                require(ownerKey(r).equals(owner.key())&&r.value("operation").equals(operationId.toString())&&!r.value("world").isEmpty()&&Objects.equals(location(r),location),CONFLICT,"Owner already has a housing slot or claim arguments changed");
                return new HexOutcome(HexClaimRules.Result.of(HexClaimRules.Reason.ALLOWED),slot(r),location.cells(),0,location.worldId());
            }
            if(owner.kind()==Owner.Kind.GUILD && !GuildService.enoughForEstate(tx,owner.id(),context.settings().guildEstateMembers())) return HexOutcome.rejected(HexClaimRules.Result.of(HexClaimRules.Reason.MEMBERS,context.settings().guildEstateMembers()));
            if(attachedGuild!=null) { require(owner.kind()==Owner.Kind.PLAYER,INVALID_INPUT,"Only player homes attach to guilds");GuildService.requireMember(tx,owner.id(),attachedGuild); }
            require(Objects.equals(attachedGuild,location.guildId())||owner.kind()==Owner.Kind.GUILD&&owner.id().equals(location.guildId()),INVALID_INPUT,"Claim guild differs from housing owner/attachment");
            var rows=worldRows(tx,location.worldId(),null);
            var land=land(context,rows);
            Set<HexCoord> anchors=candidate.kind()==HexClaimRules.Kind.GUILD_MEMBER&&attachedGuild!=null?guildLand(rows,attachedGuild):Set.of();
            var verdict=HexClaimRules.claim(land,candidate,location.cells().cells(),anchors,context.settings());
            if(!verdict.valid())return HexOutcome.rejected(verdict);
            boolean guildPlot=owner.kind()==Owner.Kind.GUILD;var rules=PlotRules.current();var heldRows=ownerRowsIn(tx,owner);int held=heldRows.size();
            if(heldRows.stream().anyMatch(h->h.value("state").equals("PACKED")))return HexOutcome.rejected(HexClaimRules.Reason.PACKED);
            if(held>=rules.tier(guildPlot).maxPlots())return HexOutcome.rejected(HexClaimRules.Result.of(guildPlot?HexClaimRules.Reason.GUILD_PLOT_LIMIT:HexClaimRules.Reason.PLOT_LIMIT,rules.tier(guildPlot).maxPlots()));
            long price=context.settings().claimCoins();
            if(price>0) {
                require(payer!=null,INVALID_INPUT,"A paid claim needs a payer");
                if(economy.balanceIn(tx,payer).available()<price)return HexOutcome.rejected(HexClaimRules.Result.of(HexClaimRules.Reason.COINS,price));
            }
            long crowns=rules.plotPrice(guildPlot,held);String voucherSpent=null;
            if(crowns>0) {
                Owner wallet=payer==null?owner:payer;
                GuildCrownService.requireSpenderIn(tx,wallet,actor);
                // A plot voucher from a supporter rank pays instead: the owner's own for a player plot, the spender's guild plot voucher for a guild plot.
                Owner holder=guildPlot?(actor==null?null:Owner.player(actor)):owner;
                voucherSpent=spendVoucherIn(tx,holder,guildPlot?RankRewards.GUILD_PLOT:RankRewards.PLOT,"hexplot-claim-voucher:"+operationId);
                if(voucherSpent!=null)crowns=0;
            }
            if(crowns>0) {
                Owner wallet=payer==null?owner:payer;
                if(crowns>maxCrowns)return HexOutcome.rejected(HexClaimRules.Reason.PRICE_CHANGED);
                if(GuildCrownService.availableIn(tx,wallet)<crowns)return HexOutcome.rejected(HexClaimRules.Result.of(wallet.kind()==Owner.Kind.GUILD?HexClaimRules.Reason.GUILD_CROWNS:HexClaimRules.Reason.PLOT_CROWNS,crowns));
                GuildCrownService.spendIn(tx,wallet,actor,crowns,"hexplot-claim:"+operationId);
            }
            if(price>0)economy.spendIn(tx,payer,price,"hexplot-claim:"+operationId);
            journal.prepareIn(tx,operationId,"CLAIM",owner,propertyId.toString());
            var data=fields("property",propertyId,"owner",owner.key(),"since",nextSince(tx,owner),"state",State.CLAIMING,"operation",operationId,"snapshotRef","","moveReservation","","attachedGuild",attachedGuild);
            // Which voucher paid for a guild plot: one still on trial (Eternal's) can be owed back later (RankService).
            if(guildPlot&&voucherSpent!=null)data.put(VOUCHER_RESERVATION,voucherSpent);
            data.putAll(locationFields(location));
            return new HexOutcome(verdict,slot(tx.save("housing_slot",propertyId.toString(),0,data)),location.cells(),Math.max(price,crowns),location.worldId());
        });
        if(outcome.ok())HexLandEvents.fire(location.worldId(),location.cells().asSet(),HexLandEvents.Cause.RESERVATION);
        return outcome;
    }

    /**
     * Adds one cell to an ACTIVE hex plot. Checks the row revision ({@code expectedRevision} from {@link Slot#revision()}
     * when the player looked; a mismatch returns CHANGED), validates with {@link HexClaimRules#expand} against every
     * row in the world, charges {@code settings.expansionPrice(cells owned)} to {@code payer}, journals an EXPAND
     * operation and saves the new cells (the durable truth). The native adapter then updates the plot projection
     * ({@code HubPlotRecord.setFootprint(footprint.withCells(outcome.cells()))}) and calls {@link #completeExpansion}.
     * Replaying the same operation id returns the saved result without charging again.
     */
    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer) {
        return expandPlot(owner,propertyId,cell,expectedRevision,operationId,kind,context,payer,-1);
    }

    /** As above; {@code firstProduction} marks the plot's first production hexagon, which every plot gets for nothing. */
    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer,boolean firstProduction) {
        return expandPlot(owner,propertyId,cell,expectedRevision,operationId,kind,context,payer,firstProduction?0:-1);
    }

    /**
     * As above with the hexagon's price worked out by the caller from its role ({@link PlotRules#hexagonPrice}); a
     * negative price means the plain flat price. A guild payer spends guild Crowns, which the actor must be allowed to.
     */
    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer,long hexagonPrice) {
        return expandPlot(owner,propertyId,cell,expectedRevision,operationId,kind,context,payer,hexagonPrice,payer==null||payer.kind()!=Owner.Kind.PLAYER?null:payer.id());
    }

    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer,long hexagonPrice,UUID actor) {
        return expandPlot(owner,propertyId,cell,expectedRevision,operationId,kind,context,payer,hexagonPrice,actor,null);
    }

    /** As above; a paid hexagon is free when the paying player holds a {@code voucher} ({@link RankRewards#HOUSE_HEX} or {@link RankRewards#PRODUCTION_HEX}), which is spent. */
    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer,long hexagonPrice,UUID actor,String voucher) {
        return expandPlot(owner,propertyId,cell,expectedRevision,operationId,kind,context,payer,hexagonPrice,actor,voucher,"");
    }

    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer,long hexagonPrice,UUID actor,String voucher,String roles) {
        return expandPlot(owner,propertyId,cell,expectedRevision,operationId,kind,context,payer,hexagonPrice,actor,voucher,roles,Long.MAX_VALUE);
    }

    public HexOutcome expandPlot(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexContext context,Owner payer,long hexagonPrice,UUID actor,String voucher,String roles,long maxCharge) {
        require(maxCharge >= 0, INVALID_INPUT, "A confirmed price is required.");
        Objects.requireNonNull(cell);Objects.requireNonNull(kind);Objects.requireNonNull(context);
        var outcome=store.transaction(tx->{
            var found=tx.find("housing_slot",propertyId.toString());
            if(found.isEmpty()||!ownerKey(found.get()).equals(owner.key()))return HexOutcome.rejected(HexClaimRules.Reason.NO_PLOT);
            var r=found.get();
            var previous=tx.find("operation",operationId.toString());
            if(previous.isPresent()) {
                require(previous.get().value("kind").equals("EXPAND")&&previous.get().value("detail").equals(expansionDetail(propertyId,cell)),CONFLICT,"Operation id reused");
                var saved=location(r);return new HexOutcome(HexClaimRules.Result.of(HexClaimRules.Reason.EXPAND_ALLOWED),slot(r),saved.cells(),0,saved.worldId());
            }
            if(r.revision()!=expectedRevision||!r.value("state").equals("ACTIVE")||!r.value("expansion").isEmpty())return HexOutcome.rejected(HexClaimRules.Reason.CHANGED);
            var location=location(r);
            if(location.cells()==null)return HexOutcome.rejected(HexClaimRules.Reason.NO_LATTICE);
            if(!location.cells().lattice().equals(context.lattice()))return HexOutcome.rejected(HexClaimRules.Reason.CHANGED);
            var land=land(context,worldRows(tx,location.worldId(),null));
            if(owner.kind()==Owner.Kind.GUILD && !GuildService.enoughForEstate(tx,owner.id(),context.settings().guildEstateMembers())) return HexOutcome.rejected(HexClaimRules.Result.of(HexClaimRules.Reason.MEMBERS,context.settings().guildEstateMembers()));
            var verdict=HexClaimRules.expand(land,kind,location.cells().asSet(),cell,context.settings());
            if(!verdict.valid())return HexOutcome.rejected(verdict);
            long price=hexagonPrice>=0?hexagonPrice:context.settings().expansionPrice(location.cells().size());
            if(price>0&&voucher!=null&&payer!=null&&payer.kind()==Owner.Kind.PLAYER&&spendVoucherIn(tx,payer,voucher,"hexplot-expand-voucher:"+operationId)!=null)price=0;
            if(price>maxCharge)return HexOutcome.rejected(HexClaimRules.Reason.PRICE_CHANGED);
            if(price>0) {
                require(payer!=null,INVALID_INPUT,"A paid expansion needs a payer");
                if(context.settings().crownPriced()) {
                    GuildCrownService.requireSpenderIn(tx,payer,actor);
                    if(GuildCrownService.availableIn(tx,payer)<price)return HexOutcome.rejected(HexClaimRules.Result.of(payer.kind()==Owner.Kind.GUILD?HexClaimRules.Reason.GUILD_CROWNS:HexClaimRules.Reason.CROWNS,price));
                    GuildCrownService.spendIn(tx,payer,actor,price,"hexplot-expand:"+operationId);
                } else {
                    if(economy.balanceIn(tx,payer).available()<price)return HexOutcome.rejected(HexClaimRules.Result.of(HexClaimRules.Reason.COINS,price));
                    economy.spendIn(tx,payer,price,"hexplot-expand:"+operationId);
                }
            }
            journal.prepareIn(tx,operationId,"EXPAND",owner,expansionDetail(propertyId,cell));
            var next=location.withCells(location.cells().with(cell));
            var data=changed(r,"expansion",operationId,"expansionCell",cell,"expansionRoles",roles,"paid",paidWith(r.value("paid"),cell,price));data.putAll(locationFields(next));
            return new HexOutcome(verdict,slot(tx.save(r.namespace(),r.key(),r.revision(),data)),next.cells(),price,next.worldId());
        });
        if(outcome.ok())((com.hexvane.eterniamod.persistence.BatchedStore)store).afterCommit(
            () -> HexLandEvents.fire(outcome.world(),Set.of(cell),HexLandEvents.Cause.RESERVATION));
        return outcome;
    }

    /**
     * Gives one cell of an ACTIVE hex plot back. Checks the revision and that no expansion is waiting, validates with
     * {@link HexClaimRules#sell}, refunds the recorded price to the plot owner once per operation,
     * saves the smaller set of cells and journals a completed SHRINK. The caller has already restored the cell's
     * ground and packed what stood on it; it then updates the plot projection. Replaying the operation id returns the
     * saved cells without paying twice. {@code charged} in the outcome is the refund.
     */
    public HexOutcome sellCell(Owner owner,UUID propertyId,HexCoord cell,long expectedRevision,UUID operationId,HexClaimRules.Kind kind,HexPlotSettings settings,Set<HexCoord> houseCells,Set<HexCoord> pathCells,Owner payee) {
        Objects.requireNonNull(cell);Objects.requireNonNull(kind);Objects.requireNonNull(settings);
        var outcome=store.transaction(tx->{
            var receipt=tx.find("operation",operationId.toString()).orElse(null);
            if(receipt!=null && receipt.value("kind").equals("SELL_PLOT")) {
                require(receipt.value("owner").equals(owner.key()) && receipt.value("detail").equals(expansionDetail(propertyId,cell)),CONFLICT,"Operation id reused");
                return new HexOutcome(HexClaimRules.Result.of(HexClaimRules.Reason.SELL_ALLOWED),null,null,0,receipt.value("world"));
            }
            var found=tx.find("housing_slot",propertyId.toString());
            if(found.isEmpty()||!ownerKey(found.get()).equals(owner.key()))return HexOutcome.rejected(HexClaimRules.Reason.NO_PLOT);
            var r=found.get();
            if(receipt!=null) {
                require(receipt.value("kind").equals("SHRINK")&&receipt.value("detail").equals(expansionDetail(propertyId,cell)),CONFLICT,"Operation id reused");
                var saved=location(r);return new HexOutcome(HexClaimRules.Result.of(HexClaimRules.Reason.SELL_ALLOWED),slot(r),saved.cells(),0,saved.worldId());
            }
            if(r.revision()!=expectedRevision||!r.value("state").equals("ACTIVE")||!r.value("expansion").isEmpty())return HexOutcome.rejected(HexClaimRules.Reason.CHANGED);
            var location=location(r);
            if(location.cells()==null)return HexOutcome.rejected(HexClaimRules.Reason.NO_LATTICE);
            var verdict=HexClaimRules.sell(location.cells().asSet(),cell,kind,settings,houseCells,pathCells);
            if(!verdict.valid())return HexOutcome.rejected(verdict);
            // What this hexagon was bought for; free hexagons (and ones from before prices were kept) give nothing back.
            long refund=paidFor(r.value("paid"),cell);
            if(refund>0) {
                require(payee!=null,INVALID_INPUT,"A paid sale needs a payee");
                if(settings.crownPriced())GuildCrownService.refundIn(tx,owner,refund,"hexplot-sell:"+operationId);
                else economy.creditIn(tx,payee,refund,"hexplot-sell:"+operationId);
            }
            if(location.cells().size()==1) {
                var op=journal.prepareIn(tx,operationId,"SELL_PLOT",owner,expansionDetail(propertyId,cell));
                var record=row(tx,"operation",op.id().toString());
                save(tx,record,"world",location.worldId(),"property",propertyId.toString());
                tx.delete(r.namespace(),r.key(),r.revision());
                return new HexOutcome(verdict,null,null,refund,location.worldId());
            }
            var op=journal.prepareIn(tx,operationId,"SHRINK",owner,expansionDetail(propertyId,cell));
            op=journal.advanceIn(tx,operationId,op.revision(),JournalService.State.WORLD_APPLIED);
            journal.advanceIn(tx,operationId,op.revision(),JournalService.State.COMPLETED);
            var next=location.withCells(location.cells().without(cell));
            var data=changed(r,"paid",paidWith(r.value("paid"),cell,-1));data.putAll(locationFields(next));
            return new HexOutcome(verdict,slot(tx.save(r.namespace(),r.key(),r.revision(),data)),next.cells(),refund,next.worldId());
        });
        if(outcome.ok())HexLandEvents.fire(outcome.world(),Set.of(cell),HexLandEvents.Cause.UNCLAIM);
        return outcome;
    }

    public record FinalSale(UUID property,UUID operation) {}

    public List<FinalSale> pendingFinalSales(String world) {
        return store.transaction(tx -> tx.scan("operation").stream()
            .filter(r -> r.value("kind").equals("SELL_PLOT") && r.value("state").equals("PREPARED") && r.value("world").equals(world))
            .map(r -> new FinalSale(UUID.fromString(r.value("property")),UUID.fromString(r.key()))).toList());
    }

    public void completeFinalSale(UUID operation) {
        store.transaction(tx -> {
            var r=row(tx,"operation",operation.toString());
            require(r.value("kind").equals("SELL_PLOT"),CONFLICT,"Not a final plot sale");
            if (!r.value("state").equals("COMPLETED")) {
                var applied=journal.advanceIn(tx,operation,r.revision(),JournalService.State.WORLD_APPLIED);
                journal.advanceIn(tx,operation,applied.revision(),JournalService.State.COMPLETED);
            }
            return null;
        });
    }

    /** The native adapter applied a paid expansion to the world projection. Idempotent. */
    public Slot completeExpansion(UUID propertyId,UUID operationId) {
        return store.transaction(tx->{
            var r=row(tx,"housing_slot",propertyId.toString());var op=row(tx,"operation",operationId.toString());
            require(op.value("kind").equals("EXPAND")&&op.value("owner").equals(ownerKey(r)),CONFLICT,"Not an expansion of this property");
            if(op.value("state").equals("COMPLETED"))return slot(r);
            require(r.value("expansion").equals(operationId.toString()),CONFLICT,"Housing operation changed");
            var applied=journal.advanceIn(tx,operationId,op.revision(),JournalService.State.WORLD_APPLIED);
            journal.advanceIn(tx,operationId,applied.revision(),JournalService.State.COMPLETED);
            return slot(save(tx,r,"expansion","","expansionCell","","expansionRoles",""));
        });
    }

    /** Paid expansions not yet applied to the world, for recovery on world load. */
    public List<PendingExpansion> pendingExpansions(String world) {
        return store.transaction(tx->tx.scan("housing_slot").stream().filter(r->!r.value("expansion").isEmpty()&&r.value("world").equals(world))
            .map(HousingService::pendingExpansion).toList());
    }
    public Optional<PendingExpansion> pendingExpansion(String world, UUID property) {
        return store.transaction(tx -> tx.find("housing_slot",property.toString())
            .filter(row -> world.equals(row.value("world")) && !row.value("expansion").isEmpty()).map(HousingService::pendingExpansion));
    }
    private static PendingExpansion pendingExpansion(TransactionalStore.Row row) {
        return new PendingExpansion(Owner.parse(ownerKey(row)),UUID.fromString(row.value("property")),UUID.fromString(row.value("expansion")),
            HexCoord.parse(row.value("expansionCell")),location(row),row.value("expansionRoles"));
    }

    private static String expansionDetail(UUID propertyId,HexCoord cell){return propertyId+" "+cell;}
    /** Saved prices of bought hexagons, {@code q:r=crowns} joined by semicolons; a negative price removes the hexagon. */
    static String paidWith(String saved,HexCoord cell,long price){
        var map=new TreeMap<String,String>();
        for(String part:saved==null?new String[0]:saved.split(";")){int eq=part.indexOf('=');if(eq>0)map.put(part.substring(0,eq),part.substring(eq+1));}
        if(price>0)map.put(cell.toString(),Long.toString(price));else map.remove(cell.toString());
        var out=new StringBuilder();for(var e:map.entrySet()){if(!out.isEmpty())out.append(';');out.append(e.getKey()).append('=').append(e.getValue());}
        return out.toString();
    }
    /** Move each recorded purchase price with the hexagon that earned the refund. */
    static String movedPaid(TransactionalStore.Row row,ClaimLocation destination) {
        String saved = row.value("paid");
        if (row.value("cells").isEmpty() || destination.cells() == null) return saved;
        var source = PlotCells.parse(row.value("lattice"), row.value("cells"));
        var mapping = source.destinationsIn(destination.cells());
        var result = new StringJoiner(";");
        for (var cell : source.cells()) {
            long price = paidFor(saved, cell);
            if (price > 0) result.add(mapping.get(cell) + "=" + price);
        }
        return result.toString();
    }
    static long paidFor(String saved,HexCoord cell){
        for(String part:saved==null?new String[0]:saved.split(";")){int eq=part.indexOf('=');if(eq>0&&part.substring(0,eq).equals(cell.toString()))return Long.parseLong(part.substring(eq+1));}
        return 0;
    }
    /** Unpacked rows in a world, optionally without one owner. */
    private static List<TransactionalStore.Row> worldRows(TransactionalStore.Transaction tx,String world,Owner except) {
        return tx.scan("housing_slot").stream().filter(r->!r.value("state").equals("PACKED")&&r.value("world").equals(world)&&(except==null||!r.key().equals(except.key()))).toList();
    }
    /** Land as the rules see it from durable rows: active cells are owned, unfinished ones reserved, rectangles cover every cell they touch. */
    private static HexClaimRules.Land land(HexContext context,List<TransactionalStore.Row> rows) {
        var owners=new HashMap<HexCoord,UUID>();var reserved=new HashSet<HexCoord>();
        for(var r:rows) {
            var location=location(r);UUID property=UUID.fromString(r.value("property"));
            Collection<HexCoord> cells=location.cells()!=null&&location.cells().lattice().equals(context.lattice())?location.cells().asSet():context.lattice().cellsTouching(location.box());
            if(r.value("state").equals("ACTIVE"))for(var c:cells)owners.put(c,property);else reserved.addAll(cells);
            if(!r.value("expansionCell").isEmpty())reserved.add(HexCoord.parse(r.value("expansionCell")));
        }
        return new HexClaimRules.Land(context.lattice(),context.street(),owners,context.blocked(),reserved);
    }
    /** Cells a new member plot of {@code guild} may touch: the estate plus member plots joined to it. */
    private static Set<HexCoord> guildLand(List<TransactionalStore.Row> rows,UUID guild) {
        Set<HexCoord> estate=new HashSet<>();var members=new ArrayList<Set<HexCoord>>();
        for(var r:rows) {
            var location=location(r);if(location.cells()==null||!r.value("state").equals("ACTIVE"))continue;
            if(ownerKey(r).equals(Owner.guild(guild).key()))estate.addAll(location.cells().asSet());
            else if(r.value("attachedGuild").equals(guild.toString()))members.add(location.cells().asSet());
        }
        return HexClaimRules.joinedGuildLand(estate,members);
    }

    private static TransactionalStore.Row matching(TransactionalStore.Transaction tx,UUID propertyId,UUID operationId) { var r=row(tx,"housing_slot",propertyId.toString());require(r.value("operation").equals(operationId.toString()),CONFLICT,"Housing operation changed");return r; }
    private static Slot slot(TransactionalStore.Row r) { return new Slot(Owner.parse(ownerKey(r)),UUID.fromString(r.value("property")),State.valueOf(r.value("state")),UUID.fromString(r.value("operation")),r.revision(),r.value("snapshotRef"),r.value("attachedGuild").isEmpty()?null:UUID.fromString(r.value("attachedGuild"))); }
    private static ClaimLocation location(TransactionalStore.Row r) { return new ClaimLocation(r.value("world"),Integer.parseInt(r.value("minX")),Integer.parseInt(r.value("minZ")),Integer.parseInt(r.value("width")),Integer.parseInt(r.value("depth")),ClaimScope.valueOf(r.value("scope")),r.value("guildId").isEmpty()?null:UUID.fromString(r.value("guildId")),Boolean.parseBoolean(r.value("buildingPresent")),r.value("cells").isEmpty()?null:PlotCells.parse(r.value("lattice"),r.value("cells"))); }
    private static Map<String,String> locationFields(ClaimLocation l) {
        return fields("world",l.worldId(),"minX",l.minX(),"minZ",l.minZ(),"width",l.width(),"depth",l.depth(),"scope",l.scope(),"guildId",l.guildId(),"buildingPresent",l.buildingPresent(),
            "lattice",l.cells()==null?null:l.cells().latticeId(),"cells",l.cells()==null?null:l.cells().text());
    }

    /** Spends one {@code voucher} that {@code who} holds and returns the spent reservation's id; null, and nothing spent, when they hold none. */
    private String spendVoucherIn(TransactionalStore.Transaction tx,Owner who,String voucher,String receipt) {
        if(who==null||ownership.availableIn(tx,who,voucher)<1)return null;
        var reservation=ownership.reserveIn(tx,who,voucher,1,receipt);ownership.finishReservationIn(tx,reservation.id(),true);return reservation.id();
    }
}
