package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class SeasonService extends DomainSupport {
    public static final String BETA_PASS = "eternia:beta_playtest";
    static final String BETA_CLAIMS = "beta_cosmetic_claim";
    static final String CROWN_CLAIMS = "season_crown_claim";
    public enum Track { FREE, PAID }
    public enum ActivityKind { KILL, MINE, HARVEST, ACQUIRE, MINIGAME, INTEGRATION,
        FISH_TRAP, PLAYTIME, DISCOVER, TRAVEL, ELITE, BOSS, TAME, ANIMAL }
    public enum Cadence { ONCE, DAILY, WEEKLY }
    public enum ObjectiveKind { COUNT, DISTINCT }
    public record Reward(Track track,int level,int index,String contentId,OwnershipService.Kind kind,long quantity) {
        public Reward{Objects.requireNonNull(track);require(level>0&&index>=0,INVALID_INPUT,"Invalid reward tier");content(contentId);Objects.requireNonNull(kind);positive(quantity);
            require(!PremiumService.CROWNS.equals(contentId)||kind==OwnershipService.Kind.QUANTITY,INVALID_INPUT,"Choose a quantity for a Crown reward.");}
    }
    public record Quest(String id,ActivityKind activity,ObjectiveKind kind,Set<String> targets,long required,long bonusXp,Long coins,Cadence cadence,String name,String goal) {
        public Quest(String id,ActivityKind activity,ObjectiveKind kind,Set<String> targets,long required,long bonusXp,Long coins){this(id,activity,kind,targets,required,bonusXp,coins,Cadence.ONCE,"","");}
        public Quest(String id,ActivityKind activity,ObjectiveKind kind,Set<String> targets,long required,long bonusXp){this(id,activity,kind,targets,required,bonusXp,null);}
        public Quest{cadence=cadence==null?Cadence.ONCE:cadence;name=name==null?"":name;goal=goal==null?"":goal;coins=coins==null?100L:coins;require(coins>=0,INVALID_INPUT,"Negative quest Coins");content(id);Objects.requireNonNull(activity);Objects.requireNonNull(kind);targets=Set.copyOf(targets);positive(required);require(bonusXp>=0,INVALID_INPUT,"Negative quest XP");}
    }
    public record Definition(String id,String name,List<Long> thresholds,List<Reward> rewards,List<Quest> quests) {
        public Definition{content(id);text(name,"season name",100);thresholds=List.copyOf(thresholds);rewards=List.copyOf(rewards);quests=List.copyOf(quests);
            require(!thresholds.isEmpty()&&thresholds.size()<=1000,INVALID_INPUT,"Invalid season levels");long previous=0;
            for(long threshold:thresholds){require(threshold>previous,INVALID_INPUT,"Thresholds must increase");previous=threshold;}
            var keys=new HashSet<String>();for(var reward:rewards){require(reward.level<=thresholds.size(),INVALID_INPUT,"Reward exceeds season level");require(keys.add(reward.track+":"+reward.level+":"+reward.index),INVALID_INPUT,"Duplicate tier reward");}
            if (BETA_PASS.equals(id)) {
                require(thresholds.size() >= 20 && thresholds.size() <= 30, INVALID_INPUT, "Choose 20 to 30 beta levels.");
                require(!rewards.isEmpty(), INVALID_INPUT, "Add the beta rewards before publishing.");
                rewards.forEach(SeasonService::validateBetaReward);
                require(quests.stream().allMatch(q -> q.coins == 0), INVALID_INPUT, "Beta quests award season points only.");
            }
            var questIds=new HashSet<String>();for(var quest:quests)require(questIds.add(quest.id),INVALID_INPUT,"Duplicate quest");}
    }
    public static void validateBetaReward(Reward reward) {
        require(reward.track == Track.FREE && isBetaCosmetic(reward), INVALID_INPUT,
            "Beta rewards must be free decorations, titles, clothing or pets.");
    }

    private static boolean isBetaCosmetic(Reward reward) {
        String contentId = reward.contentId();
        if (reward.kind() == OwnershipService.Kind.CAPABILITY ||
            (reward.kind() == OwnershipService.Kind.UNLOCK && reward.quantity() != 1)) return false;
        if (contentId.startsWith("eternia:prop/")) {
            // Workstations, service desks and the guild portal also live in the prop catalog.
            String prop = contentId.substring("eternia:prop/".length());
            return !prop.isEmpty() && !prop.startsWith("station_") && !prop.startsWith("qa_")
                && DecorationUnlock.applies(contentId);
        }
        return contentId.matches("eternia:(title|wearable|outfit|pet)/[a-z0-9_./-]+");
    }

    /** Produced by trusted adapters AFTER successful gameplay. sourceInstance is a durable NPC death,
     * natural block generation or crop growth-cycle identity, not a new UUID for every callback. */
    public record Activity(UUID eventId,UUID actor,ActivityKind kind,String targetId,long quantity,long xp,String sourceInstance,boolean qualified,Instant occurredAt) {
        public Activity(UUID eventId,UUID actor,ActivityKind kind,String targetId,long quantity,long xp,String sourceInstance,boolean qualified){this(eventId,actor,kind,targetId,quantity,xp,sourceInstance,qualified,null);}
        public Activity{Objects.requireNonNull(eventId);Objects.requireNonNull(actor);Objects.requireNonNull(kind);text(targetId,"activity target",200);positive(quantity);require(xp>=0,INVALID_INPUT,"Negative XP");text(sourceInstance,"activity source identity",240);}
    }
    /** XP one pass gives for one activity: {@code xp} for every {@code per} counted, up to {@code dailyMax} counted
     * each UTC day (0 for no limit). Rates live outside the released definition, so they can be tuned during a season. */
    public record XpRate(ActivityKind activity,long per,long xp,long dailyMax) {
        public XpRate{Objects.requireNonNull(activity);positive(per);require(xp>=0&&xp<=100000&&dailyMax>=0,INVALID_INPUT,"Invalid season XP rate");}
        long earned(long count){return Math.multiplyExact((dailyMax==0?count:Math.min(count,dailyMax))/per,xp);}
    }
    /** Today's count toward one rate. {@code earned} leaves out quest and rank bonus XP, which have no daily limit. */
    public record DailyXp(XpRate rate,long count,long earned) {}
    static final String DAILY="season_daily";
    private volatile Map<String,Map<ActivityKind,XpRate>> xpRates=Map.of();
    private volatile List<String> offered=List.of();
    /** The passes players can see, the main one first; empty for all. Any other stored pass, whoever made it, leaves every
     * player list and stops earning XP at the next login. Its saved progress and rewards stay. */
    public void offerOnly(List<String> seasonIds){offered=List.copyOf(seasonIds);}
    public synchronized void alsoOffer(String seasonId){if(offered.isEmpty()||offered.contains(seasonId))return;var next=new ArrayList<>(offered);next.add(seasonId);offered=List.copyOf(next);}
    private boolean offers(String seasonId){return offered.isEmpty()||offered.contains(seasonId);}
    /** Replaces the XP each event carries, for this pass only. An event reported with 0 XP still counts for quests alone. */
    public synchronized void configureXp(String seasonId,List<XpRate> rates){
        content(seasonId);var byKind=new EnumMap<ActivityKind,XpRate>(ActivityKind.class);
        for(var rate:rates)require(byKind.put(rate.activity,rate)==null,INVALID_INPUT,"An activity has two season XP rates");
        var next=new HashMap<>(xpRates);next.put(seasonId,Collections.unmodifiableMap(byKind));xpRates=Map.copyOf(next);
    }
    public List<DailyXp> dailyXp(UUID actor,String seasonId){
        var rates=xpRates.getOrDefault(seasonId,Map.of());if(rates.isEmpty())return List.of();
        String today=period(Cadence.DAILY,clock.instant());
        return store.transaction(tx->{var row=tx.find(DAILY,key(actor.toString(),seasonId)).filter(r->r.value("day").equals(today));
            return rates.values().stream().map(rate->{long count=row.map(r->count(r,rate.activity)).orElse(0L);return new DailyXp(rate,count,rate.earned(count));}).toList();});
    }
    private static long count(TransactionalStore.Row row,ActivityKind kind){String v=row.value(kind.name());return v.isEmpty()?0:Long.parseLong(v);}
    /** One row per player and pass, started again each UTC day. A late event from yesterday counts toward today. */
    private long activityXp(TransactionalStore.Transaction tx,Activity event,String seasonId,Instant occurred){
        var rates=xpRates.get(seasonId);if(rates==null)return event.xp;
        var rate=rates.get(event.kind);if(rate==null||event.xp==0)return 0;
        String id=key(event.actor.toString(),seasonId),day=period(Cadence.DAILY,occurred);var old=tx.find(DAILY,id);
        if(old.isPresent()&&old.get().value("day").compareTo(day)>0)day=old.get().value("day");
        String current=day;var today=old.filter(r->r.value("day").equals(current));
        long before=today.map(r->count(r,event.kind)).orElse(0L),after=Math.addExact(before,event.quantity);
        var data=today.map(r->new TreeMap<>(r.fields())).orElseGet(TreeMap::new);
        data.putAll(fields("actor",event.actor,"season",seasonId,"day",day,event.kind.name(),after));
        tx.save(DAILY,id,old.map(TransactionalStore.Row::revision).orElse(0L),data);
        return rate.earned(after)-rate.earned(before);
    }
    public record Progress(String id,String name,long xp,long totalXp,int level,boolean paid,boolean active) {}
    public record QuestProgress(Quest quest,long count,boolean completed) {}
    public record QuestNotice(String id,UUID actor,ActivityKind activity,long xp,long coins,boolean completion,String title) {public QuestNotice(String id,UUID actor,ActivityKind activity,long xp,long coins,boolean completion){this(id,actor,activity,xp,coins,completion,"");}}
    private final OwnershipService ownership;
    private final EconomyService economy;
    private final PremiumService premium;
    SeasonService(TransactionalStore s,Clock c,Supplier<UUID> i,OwnershipService ownership,EconomyService economy,PremiumService premium){super(s,c,i);this.ownership=ownership;this.economy=economy;this.premium=premium;}
    public static String paidEntitlementId(String seasonId){content(seasonId);return "eternia:season_paid/"+seasonId.replace(':','/');}
    /** The season whose premium track this content unlocks, if it is a paid pass entitlement. */
    public static Optional<String> seasonOfPaidEntitlement(String contentId){
        String prefix="eternia:season_paid/";if(contentId==null||!contentId.startsWith(prefix))return Optional.empty();
        String rest=contentId.substring(prefix.length());int slash=rest.indexOf('/');if(slash<1||slash==rest.length()-1)return Optional.empty();
        return Optional.of(rest.substring(0,slash)+":"+rest.substring(slash+1));
    }

    // ---- Sale windows: when a season's premium track and season store items can be bought ----

    /** Where a season is in its sale period. Owned passes and items are never affected; this only gates new purchases. */
    public enum SaleState {
        /** No dates set: always on sale, as before sale windows existed. */ UNSCHEDULED,
        /** Before the first day. */ UPCOMING,
        /** Between the first and last day, inclusive. */ ON_SALE,
        /** After the last day. */ ENDED, NEVER_SOLD;
        public boolean purchasable(){return this==UNSCHEDULED||this==ON_SALE;}
    }
    /** Whole calendar days in UTC, the same clock as quest resets: open from 00:00 UTC on {@code startsOn}
     * until 00:00 UTC the day after {@code endsOn}. Either end may be open (null). */
    public record SaleWindow(LocalDate startsOn,LocalDate endsOn) {
        public static final SaleWindow NONE=new SaleWindow(null,null);
        public SaleWindow{require(startsOn==null||endsOn==null||!endsOn.isBefore(startsOn),INVALID_INPUT,"The end date is before the start date.");}
        public static SaleWindow parse(String startsOn,String endsOn){return new SaleWindow(day(startsOn),day(endsOn));}
        private static LocalDate day(String value){
            if(value==null||value.isBlank())return null;
            try{return LocalDate.parse(value.strip());}catch(DateTimeException e){throw new DomainException(INVALID_INPUT,"Write dates like 2026-12-01.");}
        }
        public boolean scheduled(){return startsOn!=null||endsOn!=null;}
        public Instant opensAt(){return startsOn==null?null:startsOn.atStartOfDay(ZoneOffset.UTC).toInstant();}
        /** The first instant that is no longer on sale. */
        public Instant closesAt(){return endsOn==null?null:endsOn.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();}
        public SaleState state(Instant now){
            Objects.requireNonNull(now);if(!scheduled())return SaleState.UNSCHEDULED;
            if(opensAt()!=null&&now.isBefore(opensAt()))return SaleState.UPCOMING;
            if(closesAt()!=null&&!now.isBefore(closesAt()))return SaleState.ENDED;
            return SaleState.ON_SALE;
        }
    }
    /** What views show. {@code name} is the season's display name, or empty when the pass is not registered yet. */
    public record SaleStatus(String seasonId,String name,SaleState state,SaleWindow window) {
        public boolean purchasable(){return state.purchasable();}
    }
    private static final String WINDOW="seasonsales_window";
    /** Admin set. Dates may change while a season is live; a blank window removes the limit. */
    public void setSaleWindow(String seasonId,SaleWindow window){
        content(seasonId);Objects.requireNonNull(window);
        var data=fields("startsOn",window.startsOn,"endsOn",window.endsOn);
        store.transaction(tx->{var old=tx.find(WINDOW,seasonId);if(old.isEmpty()||!old.get().fields().equals(data))tx.save(WINDOW,seasonId,old.map(TransactionalStore.Row::revision).orElse(0L),data);return null;});
    }
    /** The authority clock, so views judge sale windows by the same time the purchase check uses. */
    public Instant now(){return clock.instant();}
    public SaleWindow saleWindow(String seasonId){return store.transaction(tx->windowIn(tx,seasonId));}
    public SaleStatus saleStatus(String seasonId){return saleStatus(seasonId,clock.instant());}
    public SaleStatus saleStatus(String seasonId,Instant now){return store.transaction(tx->statusIn(tx,seasonId,now));}
    /** Whether the premium track and season items of this season can be bought at {@code now}. */
    public boolean purchasable(String seasonId,Instant now){return saleStatus(seasonId,now).purchasable();}
    /** Every registered season plus any season with dates, for views that list many at once. */
    public Map<String,SaleStatus> saleStatuses(Instant now){
        return store.transaction(tx->{var result=new TreeMap<String,SaleStatus>();
            for(var row:tx.scan("season_definition"))result.put(row.key(),statusIn(tx,row.key(),now));
            for(var row:tx.scan(WINDOW))result.computeIfAbsent(row.key(),id->statusIn(tx,id,now));
            return Collections.unmodifiableMap(result);});
    }
    static SaleWindow windowIn(TransactionalStore.Transaction tx,String seasonId){
        return tx.find(WINDOW,seasonId).map(r->SaleWindow.parse(r.value("startsOn"),r.value("endsOn"))).orElse(SaleWindow.NONE);
    }
    static SaleStatus statusIn(TransactionalStore.Transaction tx,String seasonId,Instant now){
        var window=windowIn(tx,seasonId);String name=tx.find("season_definition",seasonId).map(r->r.value("name")).orElse("");
        return new SaleStatus(seasonId,name,BETA_PASS.equals(seasonId) ? SaleState.NEVER_SOLD : window.state(now),window);
    }
    /** Requirements and rewards are immutable; quest display text can be revised. */
    public void register(Definition definition){
        require(definition.rewards().stream().noneMatch(r -> PlaytestService.HERALD_TITLE.equals(r.contentId())),
            INVALID_INPUT, "Herald is reserved for approved creators. Choose another season reward.");
        store.transaction(tx->{Map<String,String> encoded=encode(definition);var previous=tx.find("season_definition",definition.id);
            if(previous.isPresent()) {
                // Normalize fields absent from older definitions;
                // thresholds, objectives, XP and all established reward amounts stay immutable.
                var normalized=new TreeMap<>(previous.get().fields());
                for(int n=0;n<previous.get().number("questCount");n++){normalized.putIfAbsent("q"+n+".coins","100");normalized.putIfAbsent("q"+n+".cadence","ONCE");normalized.putIfAbsent("q"+n+".name","");normalized.putIfAbsent("q"+n+".goal","");}
                addFoundationsRewards(definition,normalized,encoded);
                if(prototypeUpgrade(definition,normalized,encoded))normalized=new TreeMap<>(encoded);
                // Copy only presentation fields. IDs, targets, cadence and rewards must still match.
                for(int n=0;n<previous.get().number("questCount");n++)for(String field:List.of("name","goal")){
                    String key="q"+n+"."+field;if(encoded.containsKey(key))normalized.put(key,encoded.get(key));
                }
                require(normalized.equals(encoded),CONFLICT,"Released season definitions are immutable: "+definition.id
                    +"; differing fields (stored -> incoming): "+definitionDifferences(normalized,encoded)
                    +". Restore the released definition or publish the changed season under a new ID; existing progress and rewards must be preserved.");
                if(!previous.get().fields().equals(encoded))tx.save("season_definition",definition.id,previous.get().revision(),encoded);
            }
            else tx.save("season_definition",definition.id,0,encoded);return null;});
    }
    private static String definitionDifferences(Map<String,String> stored,Map<String,String> incoming) {
        var keys=new TreeSet<>(stored.keySet());keys.addAll(incoming.keySet());
        var differences=keys.stream().filter(key->!Objects.equals(stored.get(key),incoming.get(key))).toList();
        return String.join("; ",differences.stream().limit(12)
            .map(key->key+" ["+diagnosticValue(stored.get(key))+" -> "+diagnosticValue(incoming.get(key))+"]").toList())
            +(differences.size()>12?"; ... ("+differences.size()+" differing fields total)":"");
    }
    private static String diagnosticValue(String value) {
        if(value==null)return "<missing>";
        String escaped=value.replace("\r","\\r").replace("\n","\\n").replace("\t","\\t");
        return escaped.length()>240?escaped.substring(0,240)+"...":escaped;
    }
    /** Only the shipped reward schedule can upgrade existing Foundations claims. */
    private static final class Foundations {
        static final Set<Reward> REWARDS = bundledRewards();
        private static final Set<Integer> ORIGINAL_FREE = Set.of(1, 5, 15, 30);
        private static final Set<Integer> ORIGINAL_PAID = Set.of(1, 10, 30);

        private static Set<Reward> bundledRewards() {
            try (var input = Objects.requireNonNull(SeasonService.class.getResourceAsStream(
                    "/Server/EterniaMod/Seasons/foundations.json"));
                 var reader = new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8)) {
                return Set.copyOf(new com.google.gson.Gson().fromJson(reader, Definition.class).rewards());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        // These seven slots existed before the first additive migration.
        static boolean originalSlot(Reward reward) {
            if (reward.index() != 0) return false;
            return (reward.track() == Track.FREE ? ORIGINAL_FREE : ORIGINAL_PAID).contains(reward.level());
        }
    }
    private static void addFoundationsRewards(Definition definition,Map<String,String> old,Map<String,String> next){
        if(!definition.id.equals("eternia:foundations"))return;
        if(!Foundations.REWARDS.equals(Set.copyOf(definition.rewards)))return;
        var base=definition.rewards.stream().filter(Foundations::originalSlot).toList();
        var stored=rewardSet(old);
        var required=rewardSet(encode(new Definition(definition.id,definition.name,definition.thresholds,base,definition.quests)));
        if(!stored.containsAll(required)||!rewardSet(next).containsAll(stored))return;
        old.keySet().removeIf(k->k.matches("r[0-9]+\\..*")||k.equals("rewardCount"));
        next.forEach((k,v)->{if(k.matches("r[0-9]+\\..*")||k.equals("rewardCount"))old.put(k,v);});
    }
    private static Set<String> rewardSet(Map<String,String> encoded){
        var out=new TreeSet<String>();int count=Integer.parseInt(encoded.getOrDefault("rewardCount","0"));
        for(int n=0;n<count;n++){var sb=new StringBuilder();for(var e:new TreeMap<>(encoded).entrySet())if(e.getKey().startsWith("r"+n+"."))sb.append(e.getKey().substring(("r"+n+".").length())).append('=').append(e.getValue()).append(';');out.add(sb.toString());}
        return out;
    }
    public List<Definition> definitions(){return store.transaction(tx->tx.scan("season_definition").stream().map(SeasonService::definition).toList());}
    /** On login, keep a valid selection (including pinned quests) or choose the first published pass. */
    public void ensureSelected(UUID actor) {
        store.transaction(tx -> {
            String player=actor.toString();
            var active=tx.find("active_season",player);
            if(active.isPresent() && offers(active.get().value("season")) && tx.find("season_definition",active.get().value("season")).isPresent()) return null;
            var first=offered.isEmpty()?tx.firstKey("season_definition"):offered.stream().filter(id->tx.find("season_definition",id).isPresent()).findFirst();
            first.ifPresent(id -> {
                row(tx,"account",player);
                tx.save("active_season",player,active.map(TransactionalStore.Row::revision).orElse(0L),fields("season",id));
                progressRow(tx,actor,id);
            });
            return null;
        });
    }
    public void select(UUID actor,String seasonId){
        store.transaction(tx->{row(tx,"account",actor.toString());row(tx,"season_definition",seasonId);var existing=tx.find("active_season",actor.toString());
            if (existing.isEmpty() || !seasonId.equals(existing.get().value("season")))
                tx.save("active_season",actor.toString(),existing.map(TransactionalStore.Row::revision).orElse(0L),fields("season",seasonId));
            progressRow(tx,actor,seasonId);return null;});
    }
    public boolean recordActivity(Activity event){
        if(!event.qualified)return false;
        return store.transaction(tx->{row(tx,"account",event.actor.toString());
            var input=fields("actor",event.actor,"kind",event.kind,"target",event.targetId,"quantity",event.quantity,"xp",event.xp,"source",event.sourceInstance);
            if(event.occurredAt!=null)input.put("occurredAt",event.occurredAt.toString());
            Instant occurred=event.occurredAt==null?clock.instant():event.occurredAt;
            if(!receipt(tx,"activity_event",event.eventId.toString(),input))return false;
            // A second notification with a different event id must not reuse the same successful source.
            String source=key(event.actor.toString(),event.kind.name(),event.sourceInstance);
            var prior=tx.find("activity_source",source);if(prior.isPresent()){require(prior.get().fields().equals(input),CONFLICT,"Activity source was reused with different data");return false;}
            tx.save("activity_source",source,0,input);updateStats(tx,event);
            var active=tx.find("active_season",event.actor.toString());if(active.isEmpty())return true;
            String seasonId=active.get().value("season");Definition season=definition(row(tx,"season_definition",seasonId));var progress=progressRow(tx,event.actor,seasonId);
            long gained=activityXp(tx,event,seasonId,occurred);
            for(var quest:availableQuests(season,occurred)) {
                if(quest.activity!=event.kind||!quest.targets.isEmpty()&&!QuestTargets.countsForQuest(quest.targets,event.targetId))continue;
                String id=objectiveKey(event.actor,seasonId,quest,occurred);var existing=tx.find("season_objective",id);var state=existing.map(r->new TreeMap<>(r.fields())).orElseGet(()->new TreeMap<>(fields("count",0,"complete",false)));
                if(state.get("complete").equals("true"))continue;
                long count=Long.parseLong(state.get("count"));
                if(quest.kind==ObjectiveKind.DISTINCT){String targetKey="seen."+key(QuestTargets.distinctTarget(event.kind,event.targetId));if(!state.containsKey(targetKey)){count=Math.addExact(count,1);state.put(targetKey,event.targetId);}}
                else count=Math.addExact(count,event.quantity);
                count=Math.min(count,quest.required);state.put("count",Long.toString(count));
                if(count>=quest.required){state.put("complete","true");gained=Math.addExact(gained,quest.bonusXp);awardQuestCoins(tx,event.actor,seasonId,quest,occurred);queueQuestNotice(tx,event.actor,seasonId,quest,true,occurred);}
                tx.save("season_objective",id,existing.map(TransactionalStore.Row::revision).orElse(0L),state);
            }
            // Supporter ranks add a season pass XP bonus (SupporterRanks). One row read: the rank sync keeps player_rank
            // current at every purchase, refund, subscription end and login, so a lapsed Eternal stops at the next login.
            int bonus=gained==0?0:SupporterRanks.xpBonusPercent(tx.find(RankService.NAMESPACE,event.actor.toString()).map(r->r.fields().keySet()).orElse(Set.of()));
            // Small awards keep their hundredths, or a bonus on 1 XP would always round down to nothing.
            String carried=progress.value("bonusCarry");long hundredths=Math.addExact(carried.isEmpty()?0:Long.parseLong(carried),Math.multiplyExact(gained,bonus));
            long xp=Math.addExact(progress.number("xp"),Math.addExact(gained,hundredths/100));
            if(bonus==0)save(tx,progress,"xp",xp);else save(tx,progress,"xp",xp,"bonusCarry",hundredths%100);return true;});
    }
    public List<Progress> progress(UUID actor){
        return store.transaction(tx->{String active=tx.find("active_season",actor.toString()).map(r->r.value("season")).orElse("");
            var result=new ArrayList<Progress>();for(var definition:tx.scan("season_definition")){if(!offers(definition.key()))continue;
                Definition season=definition(definition);long xp=tx.find("season_progress",key(actor.toString(),season.id)).map(r->r.number("xp")).orElse(0L);
                int level=(int)season.thresholds.stream().filter(v->v<=xp).count();result.add(new Progress(season.id,season.name,xp,season.thresholds.getLast(),level,ownership.ownsIn(tx,Owner.player(actor),paidEntitlementId(season.id)),active.equals(season.id)));
            }return List.copyOf(result);});
    }
    public List<QuestProgress> quests(UUID actor,String seasonId){
        return store.transaction(tx->{var season=definition(row(tx,"season_definition",seasonId));Instant now=clock.instant();
            var quests=availableQuests(season,now);
            var states=tx.findAll("season_objective",quests.stream().map(q->objectiveKey(actor,seasonId,q,now)).toList());
            return quests.stream().map(q->{var state=Optional.ofNullable(states.get(objectiveKey(actor,seasonId,q,now)));boolean completed=state.map(r->Boolean.parseBoolean(r.value("complete"))).orElse(false);if(completed&&awardQuestCoins(tx,actor,seasonId,q,now))queueQuestNotice(tx,actor,seasonId,q,false,now);return new QuestProgress(q,state.map(r->r.number("count")).orElse(0L),completed);}).toList();});
    }
    /** Read the previous single pin as well as independently selected objectives. */
    private static Map<String,String> savedPins(TransactionalStore.Row active) {
        var pins = new HashMap<String,String>();
        if (!active.value("pinQuest").isEmpty()) pins.put(active.value("pinQuest"), active.value("pinObjective"));
        active.fields().forEach((key, value) -> {
            if (key.startsWith("tracked:")) pins.put(key.substring("tracked:".length()), value);
        });
        return pins;
    }

    public void pinQuest(UUID actor, String questId, boolean pin) {
        store.transaction(tx -> {
            var active = row(tx, "active_season", actor.toString());
            var pins = savedPins(active);
            if (pin) {
                var season = definition(row(tx, "season_definition", active.value("season")));
                Instant now = clock.instant();
                var quest = availableQuests(season, now).stream().filter(q -> q.id.equals(questId)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("This quest is no longer available."));
                String objective = objectiveKey(actor, season.id, quest, now);
                require(tx.find("season_objective", objective).map(r -> !Boolean.parseBoolean(r.value("complete"))).orElse(true),
                    INVALID_INPUT, "This quest is already complete.");
                if (objective.equals(pins.put(questId, objective))) return null;
            } else if (pins.remove(questId) == null) return null;
            var fields = new TreeMap<>(active.fields());
            fields.remove("pinQuest");
            fields.remove("pinObjective");
            fields.remove("tracked:" + questId);
            pins.forEach((id, objective) -> fields.put("tracked:" + id, objective));
            tx.save("active_season", active.key(), active.revision(), fields);
            return null;
        });
    }

    /** Pin the current rotation in one transaction, including quests on other journal pages. */
    public int pinAllQuests(UUID actor) {
        return store.transaction(tx -> {
            var active = tx.find("active_season", actor.toString()).orElse(null);
            if (active == null) return 0;
            var season = definition(row(tx, "season_definition", active.value("season")));
            var now = clock.instant();
            var objectives = new TreeMap<String,String>();
            for (var quest : availableQuests(season, now))
                objectives.put(quest.id, objectiveKey(actor, season.id, quest, now));
            var progress = tx.findAll("season_objective", objectives.values());
            objectives.values().removeIf(key -> progress.containsKey(key) && Boolean.parseBoolean(progress.get(key).value("complete")));
            var fields = new TreeMap<>(active.fields());
            fields.keySet().removeIf(key -> key.startsWith("tracked:") || key.equals("pinQuest") || key.equals("pinObjective"));
            objectives.forEach((id, objective) -> fields.put("tracked:" + id, objective));
            if (!fields.equals(active.fields())) tx.save("active_season", active.key(), active.revision(), fields);
            return objectives.size();
        });
    }

    public Map<UUID,List<QuestProgress>> pinnedQuests(Collection<UUID> players) {
        return pinnedQuests(players, false);
    }

    public Map<UUID,List<QuestProgress>> visiblePinnedQuests(Collection<UUID> players) {
        return pinnedQuests(players, true);
    }

    private Map<UUID,List<QuestProgress>> pinnedQuests(Collection<UUID> players, boolean visibleOnly) {
        if (players.isEmpty()) return Map.of();
        return store.transaction(tx -> {
            var accounts = tx.findAll("active_season", players.stream().map(UUID::toString).toList());
            var selected = new HashMap<String,Map<String,String>>();
            accounts.forEach((id, account) -> {
                var pins = savedPins(account);
                if (!pins.isEmpty()) selected.put(id, pins);
            });
            if (visibleOnly && !selected.isEmpty()) {
                tx.findAll(TutorialService.NAMESPACE, selected.keySet()).forEach((id, row) -> {
                    if (Boolean.parseBoolean(row.value("trackerHidden"))) selected.remove(id);
                });
            }
            if (selected.isEmpty()) return Map.of();
            Instant now = clock.instant();
            var available = new HashMap<String,List<Quest>>();
            tx.findAll("season_definition", selected.keySet().stream().map(id -> accounts.get(id).value("season")).distinct().toList())
                .forEach((id, r) -> available.put(id, availableQuests(definition(r), now)));
            var objectives = tx.findAll("season_objective", selected.values().stream().flatMap(pins -> pins.values().stream()).toList());
            var result = new HashMap<UUID,List<QuestProgress>>();
            selected.forEach((id, pins) -> {
                UUID player = UUID.fromString(id);
                String season = accounts.get(id).value("season");
                var rows = new ArrayList<QuestProgress>();
                for (var quest : available.getOrDefault(season, List.of())) {
                    String key = pins.get(quest.id);
                    if (key == null || !key.equals(objectiveKey(player, season, quest, now))) continue;
                    var state = objectives.get(key);
                    if (state == null || !Boolean.parseBoolean(state.value("complete")))
                        rows.add(new QuestProgress(quest, state == null ? 0 : state.number("count"), false));
                }
                if (!rows.isEmpty()) result.put(player, List.copyOf(rows));
            });
            return Map.copyOf(result);
        });
    }
    private boolean awardQuestCoins(TransactionalStore.Transaction tx,UUID actor,String seasonId,Quest quest,Instant at) {
        return quest.coins>0&&economy.creditIn(tx,Owner.player(actor),quest.coins,"season-quest:"+objectiveKey(actor,seasonId,quest,at));
    }
    private void queueQuestNotice(TransactionalStore.Transaction tx,UUID actor,String seasonId,Quest quest,boolean completion,Instant at) {
        String id=objectiveKey(actor,seasonId,quest,at);
        if(tx.find("quest_notice",id).isEmpty())tx.save("quest_notice",id,0,fields("actor",actor,"activity",quest.activity,"title",quest.name,"xp",completion?quest.bonusXp:0,"coins",quest.coins,"completion",completion,"createdAt",clock.instant(),"state","PENDING"));
    }
    /** One queued toast per online player in each batch. Offline players cannot starve the queue. */
    public List<QuestNotice> pendingQuestNotices(Set<UUID> online,int limit) {
        require(limit>0&&limit<=100,INVALID_INPUT,"Invalid quest notification batch");var actors=Set.copyOf(online);if(actors.isEmpty())return List.of();
        return store.transaction(tx->{var result=new ArrayList<QuestNotice>();var selected=new HashSet<UUID>();
            for(var row:tx.scan("quest_notice").stream().filter(r->r.value("state").equals("PENDING")).sorted(Comparator.comparing(r->r.value("createdAt"))).toList()) {
                UUID actor=UUID.fromString(row.value("actor"));if(!actors.contains(actor)||!selected.add(actor))continue;
                result.add(new QuestNotice(row.key(),actor,ActivityKind.valueOf(row.value("activity")),row.number("xp"),row.number("coins"),Boolean.parseBoolean(row.value("completion")),row.value("title")));if(result.size()==limit)break;
            }return List.copyOf(result);});
    }
    public void acknowledgeQuestNotice(UUID actor,String id) {
        store.transaction(tx->{var notice=row(tx,"quest_notice",id);require(notice.value("actor").equals(actor.toString()),FORBIDDEN,"Quest notification belongs to another player");if(notice.value("state").equals("PENDING"))save(tx,notice,"state","SENT");return null;});
    }
    private static String claimSource(UUID actor,String seasonId,Track track,int level,int index){
        return "season:"+key(actor.toString(),seasonId,track.name(),Integer.toString(level),Integer.toString(index));
    }
    public Reward claimReward(UUID actor,String seasonId,Track track,int level,int index){
        return store.transaction(tx->{Definition season=definition(row(tx,"season_definition",seasonId));
            var reward=season.rewards.stream().filter(r->r.track==track&&r.level==level&&r.index==index).findFirst().orElseThrow(()->new DomainException(NOT_FOUND,"Reward not found"));
            require(track==Track.FREE||ownership.ownsIn(tx,Owner.player(actor),paidEntitlementId(seasonId)),FORBIDDEN,"Paid track is not owned");
            require(progressRow(tx,actor,seasonId).number("xp")>=season.thresholds.get(level-1),INVALID_STATE,"Reward level has not been reached");
            String source = claimSource(actor,seasonId,track,level,index);
            if (PremiumService.CROWNS.equals(reward.contentId)) {
                premium.creditIn(tx,actor,reward.quantity,source);
                receipt(tx,CROWN_CLAIMS,source,fields("player",actor,"amount",reward.quantity));
                return reward;
            }
            var grant = ownership.grantIn(tx,new OwnershipService.GrantRequest(source,Owner.player(actor),reward.contentId,reward.kind,reward.quantity,null));
            if (BETA_PASS.equals(seasonId) && tx.find(BETA_CLAIMS, grant.id()).isEmpty())
                tx.save(BETA_CLAIMS, grant.id(), 0, fields("owner", grant.owner().key()));
            return reward;});
    }
    public boolean isClaimed(UUID actor,String seasonId,Track track,int level,int index){
        String id = key(claimSource(actor,seasonId,track,level,index));
        return store.transaction(tx->tx.find("grant_receipt",id).isPresent()||tx.find(CROWN_CLAIMS,id).isPresent());
    }
    public Set<Reward> claimedRewards(UUID actor,Definition season) {
        return store.transaction(tx->{
            var keys=new HashMap<String,Reward>();
            var crownKeys=new HashMap<String,Reward>();
            for(var reward:season.rewards()){
                var target=PremiumService.CROWNS.equals(reward.contentId())?crownKeys:keys;
                target.put(key(claimSource(actor,season.id(),reward.track(),reward.level(),reward.index())),reward);
            }
            var claimed=new HashSet<Reward>();
            tx.findAll("grant_receipt",keys.keySet()).keySet().forEach(id->claimed.add(keys.get(id)));
            if(!crownKeys.isEmpty())tx.findAll(CROWN_CLAIMS,crownKeys.keySet()).keySet().forEach(id->claimed.add(crownKeys.get(id)));
            return Set.copyOf(claimed);
        });
    }
    private static TransactionalStore.Row progressRow(TransactionalStore.Transaction tx,UUID actor,String seasonId){String id=key(actor.toString(),seasonId);return tx.find("season_progress",id).orElseGet(()->tx.save("season_progress",id,0,fields("actor",actor,"season",seasonId,"xp",0)));}
    private void updateStats(TransactionalStore.Transaction tx,Activity event){
        var previous=tx.find("activity_stats",event.actor.toString());long kills=previous.map(r->r.number("kills")).orElse(0L),resources=previous.map(r->r.number("resources")).orElse(0L);
        if(event.kind==ActivityKind.KILL)kills=Math.addExact(kills,event.quantity);
        if(event.kind==ActivityKind.MINE||event.kind==ActivityKind.HARVEST)resources=Math.addExact(resources,event.quantity);
        tx.save("activity_stats",event.actor.toString(),previous.map(TransactionalStore.Row::revision).orElse(0L),fields("kills",kills,"resources",resources,"updatedAt",clock.instant()));
    }
    /** Stable choices for each UTC window. One daily and weekly per activity avoids overwhelming the journal. */
    public static List<Quest> availableQuests(Definition season,Instant at){
        var result=new ArrayList<Quest>();
        for(var cadence:List.of(Cadence.DAILY,Cadence.WEEKLY)){
            var groups=new EnumMap<ActivityKind,List<Quest>>(ActivityKind.class);
            for(var quest:season.quests)if(quest.cadence==cadence)groups.computeIfAbsent(quest.activity,k->new ArrayList<>()).add(quest);
            long slot=LocalDate.parse(period(cadence,at)).toEpochDay();if(cadence==Cadence.WEEKLY)slot=Math.floorDiv(slot,7);
            for(var entry:groups.entrySet()){
                var group=entry.getValue();
                group.sort(Comparator.comparing(Quest::id));
                int index=Math.floorMod(slot+entry.getKey().ordinal()*3,group.size());
                var chosen=group.get(index);
                // Keep every other day on its released schedule, including quests already in progress.
                if(season.id.equals("eternia:foundations") && chosen.id.equals("eternia:quest/daily_zombies")){
                    if(group.size()==1)continue;
                    chosen=group.get((index+1)%group.size());
                }
                result.add(chosen);
            }
        }
        for(var quest:season.quests)if(quest.cadence==Cadence.ONCE)result.add(quest);
        return List.copyOf(result);
    }
    public static String period(Cadence cadence,Instant at){
        var date=at.atZone(ZoneOffset.UTC).toLocalDate();
        return switch(cadence){case ONCE->"";case DAILY->date.toString();case WEEKLY->date.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();};
    }
    public static Instant resetsAt(Cadence cadence,Instant at){
        if(cadence==Cadence.ONCE)return null;
        var date=LocalDate.parse(period(cadence,at));return date.plusDays(cadence==Cadence.DAILY?1:7).atStartOfDay(ZoneOffset.UTC).toInstant();
    }
    /** Legacy objective rows have hashed keys and no owner. Reconstruct only this player's keys. */
    static void clearObjectives(TransactionalStore.Transaction tx, UUID player) {
        var dates = new HashSet<Instant>();
        dates.add(Instant.now());
        for (var row : tx.scan("activity_source")) {
            if (player.toString().equals(row.value("actor")) && !row.value("occurredAt").isEmpty())
                dates.add(Instant.parse(row.value("occurredAt")));
        }
        for (var row : tx.scan("season_definition")) {
            var season = definition(row);
            var keys = new HashSet<String>();
            for (var quest : season.quests()) for (var date : dates)
                keys.add(objectiveKey(player, season.id(), quest, date));
            for (var objective : tx.findAll("season_objective", keys).values())
                tx.delete("season_objective", objective.key(), objective.revision());
        }
    }
    private static String objectiveKey(UUID actor,String season,Quest quest,Instant at){
        return quest.cadence==Cadence.ONCE?key(actor.toString(),season,quest.id):key(actor.toString(),season,quest.id,quest.cadence.name(),period(quest.cadence,at));
    }
    /** The shipped prototype's three lifetime goals may be replaced once, without changing pass rewards or XP. */
    private static boolean prototypeUpgrade(Definition next,Map<String,String> old,Map<String,String> replacement){
        if(!next.id.equals("eternia:foundations")||!old.getOrDefault("questCount","").equals("3"))return false;
        String[] ids={"hunt","miner","harvest"},amounts={"50","12","100"},kinds={"KILL","MINE","HARVEST"};
        for(int i=0;i<3;i++)if(!old.getOrDefault("q"+i+".id","").equals("eternia:quest/"+ids[i])||!old.get("q"+i+".required").equals(amounts[i])||!old.get("q"+i+".activity").equals(kinds[i])||!old.get("q"+i+".bonus").equals("8000")||!old.get("q"+i+".coins").equals("100")||!old.get("q"+i+".targets").isEmpty()||!old.get("q"+i+".cadence").equals("ONCE")||!old.get("q"+i+".kind").equals(i==1?"DISTINCT":"COUNT")||!old.get("q"+i+".name").isEmpty()||!old.get("q"+i+".goal").isEmpty())return false;
        var a=new TreeMap<>(old);var b=new TreeMap<>(replacement);
        a.keySet().removeIf(k->k.equals("questCount")||k.matches("q[0-9]+\\..*"));b.keySet().removeIf(k->k.equals("questCount")||k.matches("q[0-9]+\\..*"));
        return a.equals(b)&&next.quests.stream().allMatch(q->q.cadence!=Cadence.ONCE);
    }
    private static Map<String,String> encode(Definition d){
        var data=fields("name",d.name,"thresholds",String.join(",",d.thresholds.stream().map(Object::toString).toList()),"rewardCount",d.rewards.size(),"questCount",d.quests.size());
        for(int i=0;i<d.rewards.size();i++){var r=d.rewards.get(i);data.putAll(fields("r"+i+".track",r.track,"r"+i+".level",r.level,"r"+i+".index",r.index,"r"+i+".content",r.contentId,"r"+i+".kind",r.kind,"r"+i+".quantity",r.quantity));}
        for(int i=0;i<d.quests.size();i++){var q=d.quests.get(i);data.putAll(fields("q"+i+".id",q.id,"q"+i+".activity",q.activity,"q"+i+".kind",q.kind,"q"+i+".targets",String.join("\n",new TreeSet<>(q.targets)),"q"+i+".required",q.required,"q"+i+".bonus",q.bonusXp,"q"+i+".coins",q.coins,"q"+i+".cadence",q.cadence,"q"+i+".name",q.name,"q"+i+".goal",q.goal));}return data;
    }
    private static Definition definition(TransactionalStore.Row r){
        var rewards=new ArrayList<Reward>();for(int i=0;i<r.number("rewardCount");i++)rewards.add(new Reward(Track.valueOf(r.value("r"+i+".track")),Integer.parseInt(r.value("r"+i+".level")),Integer.parseInt(r.value("r"+i+".index")),r.value("r"+i+".content"),OwnershipService.Kind.valueOf(r.value("r"+i+".kind")),r.number("r"+i+".quantity")));
        var quests=new ArrayList<Quest>();for(int i=0;i<r.number("questCount");i++)quests.add(new Quest(r.value("q"+i+".id"),ActivityKind.valueOf(r.value("q"+i+".activity")),ObjectiveKind.valueOf(r.value("q"+i+".kind")),r.value("q"+i+".targets").isEmpty()?Set.of():Set.of(r.value("q"+i+".targets").split("\n")),r.number("q"+i+".required"),r.number("q"+i+".bonus"),r.fields().containsKey("q"+i+".coins")?r.number("q"+i+".coins"):100L,r.value("q"+i+".cadence").isEmpty()?Cadence.ONCE:Cadence.valueOf(r.value("q"+i+".cadence")),r.value("q"+i+".name"),r.value("q"+i+".goal")));
        return new Definition(r.key(),r.value("name"),Arrays.stream(r.value("thresholds").split(",")).map(Long::parseLong).toList(),rewards,quests);
    }
}
