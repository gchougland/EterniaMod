package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Small persistent activity groups. Membership and capacity are serialized in the authority. */
public final class PartyService extends DomainSupport {
    public static final int CAPACITY_LIMIT = 8;
    public static final Duration INVITE_LIFE = Duration.ofMinutes(15);
    public record Party(UUID id,UUID leader,List<UUID> members) {}
    /** An open invitation to {@code party}, sent while {@code leader} led it. */
    public record Invite(UUID party,UUID leader,int members,Instant expires) {}
    PartyService(TransactionalStore store,Clock clock,Supplier<UUID> ids){super(store,clock,ids);}
    private MemoryTable memberRows,partyRows;
    /** Keeps party membership in memory for display reads. Called once while the services start. */
    void keepInMemory(com.hexvane.eterniamod.persistence.BatchedStore batched){memberRows=new MemoryTable(batched,"party_member");partyRows=new MemoryTable(batched,"party");}
    /** {@link #findAll}, read from memory: no storage, any thread. For display only, such as the party panel. */
    public Map<UUID,Party> findAllNow(Collection<UUID> players){
        if(memberRows==null)return findAll(players);
        var out=new HashMap<UUID,Party>();
        for(UUID player:new HashSet<>(players)){
            var member=memberRows.find(player.toString());if(member.isEmpty()||member.get().value("party").isEmpty())continue;
            partyRows.find(member.get().value("party")).ifPresent(row->out.put(player,party(row)));
        }
        return Map.copyOf(out);
    }
    public Optional<Party> find(UUID player){return store.transaction(tx->findIn(tx,player));}
    /** The party of each of these players who is in one, in two reads however many players there are. */
    public Map<UUID,Party> findAll(Collection<UUID> players){
        if(players.isEmpty())return Map.of();
        return store.transaction(tx->{
            var members=tx.findAll("party_member",players.stream().map(UUID::toString).distinct().toList());
            var partyIds=members.values().stream().map(r->r.value("party")).filter(v->!v.isEmpty()).distinct().toList();
            var rows=tx.findAll("party",partyIds);var out=new HashMap<UUID,Party>();
            members.forEach((player,r)->{var row=rows.get(r.value("party"));if(row!=null)out.put(UUID.fromString(player),party(row));});
            return Map.copyOf(out);
        });
    }
    /** A party by its id, when it still has members. */
    public Optional<Party> byId(UUID party){return store.transaction(tx->partyIn(tx,party));}
    private Optional<Party> findIn(TransactionalStore.Transaction tx,UUID player){return tx.find("party_member",player.toString()).filter(r->!r.value("party").isEmpty()).map(r->party(row(tx,"party",r.value("party"))));}
    private Optional<Party> partyIn(TransactionalStore.Transaction tx,UUID party){return tx.find("party",party.toString()).filter(r->!"CLOSED".equals(r.value("state"))).map(this::party).filter(p->!p.members.isEmpty());}
    private Party party(TransactionalStore.Row row){return new Party(UUID.fromString(row.key()),UUID.fromString(row.value("leader")),Arrays.stream(row.value("members").split(",")).filter(v->!v.isEmpty()).map(UUID::fromString).toList());}
    private void member(TransactionalStore.Transaction tx,UUID player,String party){var old=tx.find("party_member",player.toString());tx.save("party_member",player.toString(),old.map(TransactionalStore.Row::revision).orElse(0L),fields("party",party));}
    private static String joined(List<UUID> members){return String.join(",",members.stream().map(UUID::toString).toList());}
    public Party create(UUID actor){return store.transaction(tx->{row(tx,"account",actor.toString());var existing=findIn(tx,actor);if(existing.isPresent())return existing.get();UUID id=ids.get();var p=party(tx.save("party",id.toString(),0,fields("leader",actor,"members",actor,"state","ACTIVE")));member(tx,actor,id.toString());return p;});}
    public void invite(UUID actor,UUID target){store.transaction(tx->{require(!actor.equals(target),INVALID_INPUT,"Choose another player");row(tx,"account",target.toString());var party=findIn(tx,actor).orElseThrow(()->new DomainException(NOT_FOUND,"Create a party first"));
        require(party.leader.equals(actor),FORBIDDEN,"Only the party leader can invite");require(party.members.size()<CAPACITY_LIMIT,CAPACITY,"Party is full");require(findIn(tx,target).isEmpty(),CONFLICT,"Player already has a party");
        require(!FriendService.blockedIn(tx,target,actor),FORBIDDEN,"That player is not taking party invites from you.");
        String id=party.id+":"+target;var prior=tx.find("party_invite",id);tx.save("party_invite",id,prior.map(TransactionalStore.Row::revision).orElse(0L),fields("party",party.id,"target",target,"leader",actor,"expires",clock.instant().plus(INVITE_LIFE)));
        index(tx,target,party.id,true);return null;});}
    /** Joins the party {@code leader} (or any of its members) belongs to. Kept for {@code /e party accept <player>}. */
    public Party accept(UUID actor,UUID leader){return store.transaction(tx->{var target=findIn(tx,leader).orElseThrow(()->new DomainException(NOT_FOUND,"Party no longer exists"));return acceptIn(tx,actor,target);});}
    /** Joins a party by its id, for the invite buttons. */
    public Party acceptParty(UUID actor,UUID party){return store.transaction(tx->{var target=partyIn(tx,party).orElseThrow(()->new DomainException(NOT_FOUND,"Party no longer exists"));return acceptIn(tx,actor,target);});}
    private Party acceptIn(TransactionalStore.Transaction tx,UUID actor,Party target){var current=findIn(tx,actor);if(current.isPresent()){require(current.get().id.equals(target.id),CONFLICT,"Leave your current party first");return current.get();}
        var invite=tx.find("party_invite",target.id+":"+actor).orElseThrow(()->new DomainException(NOT_FOUND,"You have no invitation to that party"));require(Instant.parse(invite.value("expires")).isAfter(clock.instant()),INVALID_STATE,"Party invitation expired");require(target.members.size()<CAPACITY_LIMIT,CAPACITY,"Party is full");
        var members=new ArrayList<>(target.members);members.add(actor);var record=row(tx,"party",target.id.toString());var updated=party(save(tx,record,"members",joined(members)));member(tx,actor,target.id.toString());save(tx,invite,"expires",clock.instant());index(tx,actor,target.id,false);return updated;}
    /** Turns down an invitation. Returns false, changing nothing, when there was no open invite to turn down. */
    public boolean decline(UUID actor,UUID party){return store.transaction(tx->{var invite=tx.find("party_invite",party+":"+actor);
        boolean open=invite.isPresent()&&Instant.parse(invite.get().value("expires")).isAfter(clock.instant());if(open)save(tx,invite.get(),"expires",clock.instant());index(tx,actor,party,false);return open;});}
    /** Turns down the invitation from the party {@code leader} belongs to. */
    public UUID declineFrom(UUID actor,UUID leader){return store.transaction(tx->{var party=findIn(tx,leader).orElseThrow(()->new DomainException(NOT_FOUND,"Party no longer exists"));var invite=tx.find("party_invite",party.id+":"+actor);
        require(invite.isPresent()&&Instant.parse(invite.get().value("expires")).isAfter(clock.instant()),NOT_FOUND,"You have no invitation from that party");save(tx,invite.get(),"expires",clock.instant());index(tx,actor,party.id,false);return party.id;});}
    /** Open invitations to {@code actor}, newest first. Ended ones and ones to parties that closed are left out. */
    public List<Invite> invites(UUID actor){return store.transaction(tx->{var index=tx.find("party_invite_index",actor.toString());if(index.isEmpty())return List.<Invite>of();var out=new ArrayList<Invite>();Instant now=clock.instant();
        for(String id:index.get().value("parties").split(",")){if(id.isEmpty())continue;var invite=tx.find("party_invite",id+":"+actor);if(invite.isEmpty())continue;Instant expires=Instant.parse(invite.get().value("expires"));if(!expires.isAfter(now))continue;
            var party=partyIn(tx,UUID.fromString(id));if(party.isEmpty())continue;out.add(new Invite(party.get().id,party.get().leader,party.get().members.size(),expires));}
        out.sort(Comparator.comparing(Invite::expires).reversed());return List.copyOf(out);});}
    private void index(TransactionalStore.Transaction tx,UUID target,UUID party,boolean add){var old=tx.find("party_invite_index",target.toString());var ids=new LinkedHashSet<String>();
        old.ifPresent(r->Arrays.stream(r.value("parties").split(",")).filter(v->!v.isEmpty()).forEach(ids::add));boolean changed=add?ids.add(party.toString()):ids.remove(party.toString());if(!changed)return;
        tx.save("party_invite_index",target.toString(),old.map(TransactionalStore.Row::revision).orElse(0L),fields("parties",String.join(",",ids)));}
    public void leave(UUID actor){store.transaction(tx->{var current=findIn(tx,actor);if(current.isEmpty())return null;var party=current.get();var members=new ArrayList<>(party.members);members.remove(actor);var record=row(tx,"party",party.id.toString());
        save(tx,record,"members",joined(members),"leader",members.isEmpty()?party.leader:members.contains(party.leader)?party.leader:members.getFirst(),"state",members.isEmpty()?"CLOSED":"ACTIVE");member(tx,actor,"");return null;});}
    /** The leader removes another member. Returns the party as it is now. */
    public Party kick(UUID actor,UUID target){return store.transaction(tx->{var party=leaderParty(tx,actor);require(!actor.equals(target),INVALID_INPUT,"Use Leave to leave your own party");require(party.members.contains(target),NOT_FOUND,"That player is not in your party");
        var members=new ArrayList<>(party.members);members.remove(target);var updated=party(save(tx,row(tx,"party",party.id.toString()),"members",joined(members)));member(tx,target,"");return updated;});}
    /** The leader hands leadership to another member. Returns the party as it is now. */
    public Party promote(UUID actor,UUID target){return store.transaction(tx->{var party=leaderParty(tx,actor);require(!actor.equals(target),INVALID_INPUT,"You already lead the party");require(party.members.contains(target),NOT_FOUND,"That player is not in your party");
        return party(save(tx,row(tx,"party",party.id.toString()),"leader",target));});}
    /** The leader closes the party and everyone leaves it. Returns the party as it was, so its members can be told. */
    public Party disband(UUID actor){return store.transaction(tx->{var party=leaderParty(tx,actor);save(tx,row(tx,"party",party.id.toString()),"members","","state","CLOSED");for(UUID member:party.members)member(tx,member,"");return party;});}
    private Party leaderParty(TransactionalStore.Transaction tx,UUID actor){var party=findIn(tx,actor).orElseThrow(()->new DomainException(NOT_FOUND,"You are not in a party"));require(party.leader.equals(actor),FORBIDDEN,"Only the party leader can do that");return party;}
}
