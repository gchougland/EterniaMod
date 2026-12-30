package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Non-transferable Crowns. Price, debit, receipt and delivery commit in one authority transaction. */
public final class PremiumService extends DomainSupport {
    public static final String CROWNS="eternia:currency/crowns";
    public record Balance(long available,long owed) {}
    public static String categoryLabel(String category) {
        return "Season passes".equals(category) ? "Season Passes" : category;
    }

    /** {@code season} ties an item to a season's sale window (empty for ordinary items). A paid pass
     * entitlement benefit ties the item to its season automatically. */
    public record Item(String id,int revision,String name,String description,String category,long price,
                       List<CommerceService.Benefit> benefits,String season,Map<String,Long> bundlePrices) {
        public Item(String id,int revision,String name,String description,String category,long price,List<CommerceService.Benefit> benefits,String season){this(id,revision,name,description,category,price,benefits,season,Map.of());}
        public Item(String id,int revision,String name,String description,String category,long price,List<CommerceService.Benefit> benefits){this(id,revision,name,description,category,price,benefits,"");}
        public Item {
            season=season==null?"":season.strip();if(!season.isEmpty())content(season);
            content(id);require(revision>0,INVALID_INPUT,"Invalid store revision");text(name,"item name",80);
            text(description,"description",240);text(category,"category",40);positive(price);
            benefits=List.copyOf(benefits);require(!benefits.isEmpty()&&benefits.size()<=20,INVALID_INPUT,"Invalid item benefits");
            require(benefits.stream().noneMatch(b->b.expiresWithSubscription()||b.contentId().equals(CROWNS)),INVALID_INPUT,"Crown items must grant permanent content, never currency");
            bundlePrices=bundlePrices==null?Map.of():Map.copyOf(bundlePrices);
            if(!bundlePrices.isEmpty()){
                var ids=new HashSet<String>();long total=0;
                for(var b:benefits){
                    require(b.kind()==OwnershipService.Kind.UNLOCK && b.quantity()==1 && ids.add(b.contentId()),INVALID_INPUT,"Bundles require distinct permanent unlocks");
                    total=Math.addExact(total,positive(bundlePrices.getOrDefault(b.contentId(),0L)));
                }
                require(ids.size()>=2 && ids.equals(bundlePrices.keySet()) && total==price,INVALID_INPUT,"Bundle shares must add up to the set price");
            }
        }
    }
    public record Order(String id,String itemId,String name,long crowns,String state) {}
    private final OwnershipService ownership;
    private java.util.function.Consumer<StoreSale> sold=sale->{};
    PremiumService(TransactionalStore s,Clock c,Supplier<UUID> i,OwnershipService ownership){super(s,c,i);this.ownership=ownership;}
    /** Told of each new order inside its transaction, never of a retry. */
    void onSold(java.util.function.Consumer<StoreSale> listener){sold=Objects.requireNonNull(listener);}
    public Balance balance(UUID player){return store.transaction(tx->{long n=net(tx,player);return new Balance(Math.max(0,n),n<0?Math.negateExact(n):0);});}
    /** A player's Crowns, inside the caller's transaction (housing charges them with its own changes). */
    static long balanceIn(TransactionalStore.Transaction tx,UUID player){return tx.find("premium_wallet",player.toString()).map(r->r.number("balance")).orElse(0L);}
    /**
     * Spends ({@code delta} below zero) or gives back Crowns for a housing change, inside the caller's transaction. A
     * receipt is used once: replaying the same change does nothing. Spending never takes the balance below zero.
     */
    static boolean housingIn(TransactionalStore.Transaction tx,UUID player,long delta,String receipt){
        if(delta==0||tx.find("premium_housing",receipt).isPresent())return false;
        var r=tx.find("premium_wallet",player.toString());long next=Math.addExact(balanceIn(tx,player),delta);
        require(next>=0,INSUFFICIENT_BALANCE,"You need more Crowns.");
        tx.save("premium_wallet",player.toString(),r.map(TransactionalStore.Row::revision).orElse(0L),fields("balance",next));
        tx.save("premium_housing",receipt,0,fields("player",player,"delta",delta));
        return true;
    }
    private long net(TransactionalStore.Transaction tx,UUID player){return tx.find("premium_wallet",player.toString()).map(r->r.number("balance")).orElse(0L);}
    private void adjust(TransactionalStore.Transaction tx,UUID player,long delta){var r=tx.find("premium_wallet",player.toString());tx.save("premium_wallet",player.toString(),r.map(TransactionalStore.Row::revision).orElse(0L),fields("balance",Math.addExact(net(tx,player),delta)));}
    void creditIn(TransactionalStore.Transaction tx,UUID player,long amount,String source){
        positive(amount);row(tx,"account",player.toString());
        if(!receipt(tx,"premium_credit",source,fields("player",player,"amount",amount)))return;
        adjust(tx,player,amount);tx.save("premium_credit_state",key(source),0,fields("player",player,"amount",amount,"reversed",false,"at",clock.instant()));
    }
    /** Only local setup adapters may call this. Paid credit uses verified CommerceService; support uses audited grants. */
    public void creditLocalExample(UUID player,long amount,String source){require(source.startsWith("local-playground:"),INVALID_INPUT,"Local credit requires a playground receipt");store.transaction(tx->{creditIn(tx,player,amount,source);return null;});}
    void reverseCreditIn(TransactionalStore.Transaction tx,String source){
        var r=tx.find("premium_credit_state",key(source));if(r.isEmpty()||r.get().value("reversed").equals("true"))return;
        adjust(tx,UUID.fromString(r.get().value("player")),Math.negateExact(r.get().number("amount")));save(tx,r.get(),"reversed",true,"reversedAt",clock.instant());
    }
    public void register(Item item){store.transaction(tx->{var data=encode(item);String key=item.id()+":"+item.revision();var r=tx.find("premium_item",key);if(r.isPresent())require(r.get().fields().equals(data),CONFLICT,"Crown item revisions are immutable");else tx.save("premium_item",key,0,data);return null;});}
    /** Takes an item off the Crown store, or puts it back. Owners keep what they bought. */
    public void setListed(String itemId,boolean listed){content(itemId);store.transaction(tx->{
        var r=tx.find("premium_listing",itemId);String value=listed?"listed":"retired";
        if(r.isEmpty())tx.save("premium_listing",itemId,0,fields("state",value));
        else if(!r.get().value("state").equals(value))tx.save("premium_listing",itemId,r.get().revision(),changed(r.get(),"state",value));
        return null;});}
    private static boolean retired(TransactionalStore.Transaction tx,String itemId){return tx.find("premium_listing",itemId).map(r->r.value("state").equals("retired")).orElse(false);}
    /** The latest revision of every item on sale, leaving out items taken off the store. */
    public List<Item> listed(){return store.transaction(tx->{var retired=retiredIn(tx);var out=new ArrayList<Item>();for(Item i:latestIn(tx))if(!retired.contains(i.id()))out.add(i);return List.copyOf(out);});}
    /** Ids of the items taken off the store. */
    public Set<String> retiredIds(){return store.transaction(PremiumService::retiredIn);}
    private static Set<String> retiredIn(TransactionalStore.Transaction tx){var out=new TreeSet<String>();for(var r:tx.scan("premium_listing"))if(r.value("state").equals("retired"))out.add(r.key());return Collections.unmodifiableSet(out);}
    /** The latest revision of every item ever registered, including items taken off the store. */
    public List<Item> items(){return store.transaction(PremiumService::latestIn);}
    private static List<Item> latestIn(TransactionalStore.Transaction tx){var latest=new TreeMap<String,Item>();for(var r:tx.scan("premium_item")){Item i=decode(r);latest.merge(i.id(),i,(a,b)->a.revision()>b.revision()?a:b);}return List.copyOf(latest.values());}
    public boolean alreadyOwned(UUID player,Item item){return store.transaction(tx->owned(tx,player,item));}
    public Set<String> ownedListings(UUID player, List<Item> items) {
        return store.transaction(tx -> {
            var content = ownership.ownedContentIn(tx, Owner.player(player));
            var listings = new HashSet<String>();
            for (var item : items) if (owned(item, content::contains)) listings.add(item.id());
            return Set.copyOf(listings);
        });
    }
    private boolean owned(TransactionalStore.Transaction tx, UUID player, Item item) {
        Owner owner = Owner.player(player);
        return owned(item, id -> ownership.ownsIn(tx, owner, id));
    }
    public static boolean owned(Item item, java.util.function.Predicate<String> ownsContent) {
        return item.benefits().stream().allMatch(benefit -> {
            // Companions use quantity grants to create individual pets in the collection.
            boolean repeatable = benefit.kind() == OwnershipService.Kind.QUANTITY
                && !benefit.contentId().startsWith("eternia:pet/") && !DecorationUnlock.applies(benefit.contentId());
            return !repeatable && ownsContent.test(benefit.contentId());
        });
    }
    public record Quote(long price,Set<String> missing){
        public Quote { missing=Set.copyOf(missing); }
    }
    public static Quote quote(Item item,Set<String> owned){
        if(item.bundlePrices().isEmpty())return new Quote(item.price(),Set.of());
        var missing=new HashSet<>(item.bundlePrices().keySet());missing.removeAll(owned);
        return new Quote(missing.stream().mapToLong(item.bundlePrices()::get).sum(),missing);
    }
    /** Expected price/revision comes from the server-rendered confirmation; never from a client price field. */
    public Order purchase(UUID player,String itemId,int revision,long expectedPrice,String requestId){
        return purchase(player,itemId,revision,expectedPrice,requestId,null);
    }
    public Order purchase(UUID player,String itemId,int revision,long expectedPrice,String requestId,Set<String> reviewedMissing){
        Objects.requireNonNull(player);content(itemId);text(requestId,"purchase request",160);
        return store.transaction(tx->{row(tx,"account",player.toString());String orderId=key(player.toString(),requestId);
            var input=fields("player",player,"item",itemId,"revision",revision,"price",expectedPrice);
            var previous=tx.find("premium_order",orderId);if(previous.isPresent()){for(var e:input.entrySet())require(previous.get().value(e.getKey()).equals(e.getValue()),CONFLICT,"Purchase request was reused");return order(previous.get());}
            Item item=decode(row(tx,"premium_item",itemId+":"+revision));
            require(tx.scan("premium_item").stream().map(PremiumService::decode).noneMatch(i->i.id().equals(itemId)&&i.revision()>revision),CONFLICT,"This item has changed. Reopen the store to review its current price.");

            require(!retired(tx,itemId),INVALID_STATE,"This item is no longer in the store.");
            var content=ownership.ownedContentIn(tx,Owner.player(player));
            require(!owned(item,content::contains),INVALID_STATE,"You already own this item.");
            var quote=quote(item,content);
            require(expectedPrice==quote.price() && (reviewedMissing==null || reviewedMissing.equals(quote.missing())),CONFLICT,"This offer has changed. Review it again before buying.");
            // Season items sell only inside their season's window. Retries of an earlier order returned above.
            var season=seasonOf(item);
            if(season.isPresent()){var sale=SeasonService.statusIn(tx,season.get(),clock.instant());require(sale.purchasable(),INVALID_STATE,com.hexvane.eterniamod.seasonsales.SeasonSaleText.rejection(sale));}
            require(net(tx,player)>=quote.price(),INSUFFICIENT_BALANCE,"You need more Crowns for this item.");
            adjust(tx,player,-quote.price());int n=0;var grants=new ArrayList<String>();
            for(var b:item.benefits()){if(!item.bundlePrices().isEmpty()&&!quote.missing().contains(b.contentId()))continue;String grant="crown-order:"+orderId+":"+(n++);ownership.grantIn(tx,new OwnershipService.GrantRequest(grant,Owner.player(player),b.contentId(),b.kind(),b.quantity(),null));grants.add(grant);}
            input.putAll(fields("name",item.name(),"state","DELIVERED","at",clock.instant(),"grants",String.join("\n",grants)));var saved=order(tx.save("premium_order",orderId,0,input));
            sold.accept(new StoreSale(orderId,false,player,item.name(),1,quote.price(),false));return saved;
        });
    }
    /** The season whose sale window governs this item, if any. */
    public static Optional<String> seasonOf(Item item){
        if(!item.season().isEmpty())return Optional.of(item.season());
        return item.benefits().stream().map(b->SeasonService.seasonOfPaidEntitlement(b.contentId())).flatMap(Optional::stream).findFirst();
    }
    /** Sale status for each season item, keyed by item ID. Ordinary items are absent. */
    public Map<String,SeasonService.SaleStatus> sales(Collection<Item> items,java.time.Instant now){
        return store.transaction(tx->{var result=new TreeMap<String,SeasonService.SaleStatus>();
            for(var item:items)seasonOf(item).ifPresent(season->result.put(item.id(),SeasonService.statusIn(tx,season,now)));
            return Collections.unmodifiableMap(result);});
    }
    public List<Order> orders(UUID player){return store.transaction(tx->tx.scan("premium_order").stream().filter(r->r.value("player").equals(player.toString())).map(PremiumService::order).toList());}
    private static Order order(TransactionalStore.Row r){return new Order(r.key(),r.value("item"),r.value("name"),r.number("price"),r.value("state"));}
    private static Map<String,String> encode(Item i){var f=fields("id",i.id(),"revision",i.revision(),"name",i.name(),"description",i.description(),"category",i.category(),"price",i.price(),"count",i.benefits().size());if(!i.season().isEmpty())f.put("season",i.season());for(int n=0;n<i.benefits().size();n++){var b=i.benefits().get(n);if(!i.bundlePrices().isEmpty())f.put("b"+n+".bundlePrice",i.bundlePrices().get(b.contentId()).toString());f.putAll(fields("b"+n+".id",b.contentId(),"b"+n+".kind",b.kind(),"b"+n+".quantity",b.quantity()));}return f;}
    private static Item decode(TransactionalStore.Row r){var bs=new ArrayList<CommerceService.Benefit>();for(int n=0;n<r.number("count");n++)bs.add(new CommerceService.Benefit(r.value("b"+n+".id"),OwnershipService.Kind.valueOf(r.value("b"+n+".kind")),r.number("b"+n+".quantity"),false));var shares=new HashMap<String,Long>();for(int n=0;n<bs.size();n++)if(r.fields().containsKey("b"+n+".bundlePrice"))shares.put(bs.get(n).contentId(),r.number("b"+n+".bundlePrice"));return new Item(r.value("id"),(int)r.number("revision"),r.value("name"),r.value("description"),r.value("category"),r.number("price"),bs,r.value("season"),shares);}
}
