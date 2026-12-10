package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Durable join between console execution and signature-verified provider lines. Neither half grants alone. */
public final class CommerceIngressService extends DomainSupport {
    private final CommerceService commerce;
    CommerceIngressService(TransactionalStore s,Clock c,Supplier<UUID> i,CommerceService commerce){super(s,c,i);this.commerce=commerce;}
    public void expectConsole(String transaction,String packageId,UUID recipient,long quantity,int productRevision){
        text(transaction,"transaction",160);text(packageId,"package",100);positive(quantity);require(quantity<=1000&&productRevision>0,INVALID_INPUT,"Invalid mapped purchase");
        var data=fields("transaction",transaction,"package",packageId,"recipient",Owner.player(recipient).key(),"quantity",quantity,"revision",productRevision);
        store.transaction(tx->{receipt(tx,"tebex_console",key(transaction,packageId),data);return null;});
    }
    public void stageVerifiedLine(CommerceService.VerifiedPurchase purchase){
        stageVerifiedLines(List.of(purchase));
    }
    public void stageVerifiedLines(List<CommerceService.VerifiedPurchase> purchases){
        stageVerifiedLines(purchases,Map.of());
    }
    /** Only the signature-verified adapter may supply provider IDs from the same replayed payment.
     * Repairs the old recipient parser before any fulfillment, with the independently recorded console as proof. */
    public void stageVerifiedLines(List<CommerceService.VerifiedPurchase> purchases,Map<String,UUID> legacyRecipients){
        purchases=List.copyOf(purchases);require(purchases.size()<=100,CAPACITY,"Too many payment lines");var staged=new LinkedHashMap<String,Map<String,String>>();
        for(var purchase:purchases){require(purchase.provider().equals("tebex"),INVALID_INPUT,"Wrong provider");String id=key(purchase.transactionId(),purchase.packageId());
            require(!staged.containsKey(id),CONFLICT,"Duplicate package lines require review");
            staged.put(id,fields("transaction",purchase.transactionId(),"line",purchase.lineId(),"package",purchase.packageId(),"recipient",purchase.recipient().key(),"quantity",purchase.quantity(),"revision",purchase.productRevision(),"subscription",purchase.subscriptionId(),"start",purchase.periodStart(),"end",purchase.paidUntil()));}
        store.transaction(tx->{staged.forEach((id,data)->{
            String rowKey=key(id);var previous=tx.find("tebex_verified",rowKey);
            UUID legacy=legacyRecipients.get(data.get("package"));
            if(previous.isPresent()&&!previous.get().fields().equals(data)&&legacy!=null){
                var old=previous.get();var expected=tx.find("tebex_console",rowKey);
                require(old.value("recipient").equals(Owner.player(legacy).key())&&changed(old,"recipient",data.get("recipient")).equals(data),CONFLICT,"Only the legacy provider recipient may be repaired");
                require(tx.find("account",legacy.toString()).isEmpty()&&tx.find("tebex_done",rowKey).isEmpty()&&tx.find("tebex_review",rowKey).isEmpty()
                    &&tx.find("tebex_identity_repair",rowKey).isEmpty()&&tx.find("tebex_reversal",data.get("transaction")).isEmpty()
                    &&tx.find("commerce_purchase",key("tebex",data.get("transaction"),data.get("line"))).isEmpty(),CONFLICT,"Purchase requires manual review");
                require(expected.isPresent(),CONFLICT,"Recipient repair requires the console receipt");
                for(String field:List.of("transaction","package","recipient","quantity","revision"))require(expected.get().value(field).equals(data.get(field)),CONFLICT,"Repaired receipt must match the console");
                tx.save("tebex_identity_repair",rowKey,0,fields("transaction",data.get("transaction"),"package",data.get("package"),"previousRecipient",old.value("recipient"),"recipient",data.get("recipient")));
                tx.save("tebex_verified",rowKey,old.revision(),data);
            }else receipt(tx,"tebex_verified",id,data);
        });return null;});
    }
    /** May be retried after a crash between grant commit and queue acknowledgement. */
    public int reconcile(int limit){
        require(limit>0&&limit<=100,CAPACITY,"Reconciliation batch must be 1..100");
        var candidates=store.transaction(tx->candidates(tx,limit));int delivered=0;
        for(var verified:candidates){
            var decision=store.transaction(tx->{if(tx.find("tebex_reversal",verified.value("transaction")).isPresent())return "REVERSED";
                if(tx.find("tebex_review",verified.key()).isPresent())return "REVIEW";
                var expected=tx.find("tebex_console",verified.key());if(expected.isEmpty())return "WAITING";
                for(String field:List.of("transaction","package","recipient","quantity","revision"))if(!expected.get().value(field).equals(verified.value(field))){tx.save("tebex_review",verified.key(),0,fields("transaction",verified.value("transaction"),"package",verified.value("package"),"reason","CONSOLE_MISMATCH"));return "REVIEW";}return "READY";});
            if(decision.equals("WAITING"))continue;
            if(decision.equals("REVIEW"))continue;
            if(decision.equals("REVERSED")){var reversal=store.transaction(tx->row(tx,"tebex_reversal",verified.value("transaction")));commerce.reverseTebexTransaction(verified.value("transaction"),reversal.value("reason"));}
            if(decision.equals("READY")){
                var result=commerce.fulfill(new CommerceService.VerifiedPurchase("tebex",verified.value("transaction"),verified.value("line"),verified.value("package"),Integer.parseInt(verified.value("revision")),Owner.parse(verified.value("recipient")),verified.number("quantity"),verified.value("subscription"),instant(verified.value("start")),instant(verified.value("end"))));
                if(result.state().equals("PENDING"))continue;
                // A reversal arriving during fulfillment is replayed after fulfillment, never forgotten.
                var reversal=store.transaction(tx->tx.find("tebex_reversal",verified.value("transaction")));
                if(reversal.isPresent())commerce.reverse(result.id(),"tebex-reversal:"+result.id(),reversal.get().value("reason"));
                delivered++;
            }
            store.transaction(tx->{if(tx.find("tebex_done",verified.key()).isEmpty())tx.save("tebex_done",verified.key(),0,fields("state",decision));return null;});
        }reconcileControls(limit);return delivered;
    }
    private List<TransactionalStore.Row> candidates(TransactionalStore.Transaction tx,int limit){
        var all=tx.scan("tebex_verified");var allKeys=all.stream().map(TransactionalStore.Row::key).toList();
        tx.findAll("tebex_done",allKeys);tx.findAll("tebex_review",allKeys);
        var verified=all.stream().filter(r->tx.find("tebex_done",r.key()).isEmpty()&&tx.find("tebex_review",r.key()).isEmpty()).toList();
        var keys=verified.stream().map(TransactionalStore.Row::key).toList();tx.findAll("tebex_console",keys);
        tx.findAll("tebex_reversal",verified.stream().map(r->r.value("transaction")).toList());
        tx.findAll("commerce_product",verified.stream().map(r->r.value("package")+":"+r.value("revision")).toList());
        tx.findAll("account",verified.stream().map(r->Owner.parse(r.value("recipient"))).filter(o->o.kind()==Owner.Kind.PLAYER).map(o->o.id().toString()).toList());
        tx.findAll("guild",verified.stream().map(r->Owner.parse(r.value("recipient"))).filter(o->o.kind()==Owner.Kind.GUILD).map(o->o.id().toString()).toList());
        return verified.stream().filter(r->tx.find("tebex_done",r.key()).isEmpty()&&tx.find("tebex_review",r.key()).isEmpty()&&
            (tx.find("tebex_reversal",r.value("transaction")).isPresent()||tx.find("tebex_console",r.key()).isPresent()&&tx.find("commerce_product",r.value("package")+":"+r.value("revision"))
                .map(product->CommerceService.canDeliverTo(tx,Owner.parse(r.value("recipient")),CommerceService.product(product))).orElse(false))).limit(limit).toList();
    }
    /** What happened to one Tebex transaction, step by step, for staff. Reads only; scans, so run it on a storage worker. */
    public List<String> trace(String transaction){
        text(transaction,"transaction",160);
        return store.transaction(tx->{
            var out=new ArrayList<String>();var recipients=new LinkedHashSet<String>();
            var verified=tx.scan("tebex_verified").stream().filter(r->r.value("transaction").equals(transaction)).toList();
            var console=tx.scan("tebex_console").stream().filter(r->r.value("transaction").equals(transaction)).toList();
            if(verified.isEmpty())out.add("Payment notice: none. Tebex's signed webhook for this transaction never arrived.");
            for(var v:verified){
                recipients.add(v.value("recipient"));
                out.add("Payment notice: package "+v.value("package")+" for "+v.value("recipient")+".");
                var c=tx.find("tebex_console",v.key());
                out.add(c.isEmpty()?"Delivery command: not run yet. Tebex has not run eternia-tebex for this package, so nothing was granted."
                    :"Delivery command: run for "+c.get().value("recipient")+".");
                tx.find("tebex_review",v.key()).ifPresent(r->out.add("Held for review: "+r.value("reason")+"."));
                tx.find("tebex_done",v.key()).ifPresent(r->out.add("Processed: "+r.value("state")+"."));
            }
            for(var c:console)if(verified.stream().noneMatch(v->v.key().equals(c.key()))){
                recipients.add(c.value("recipient"));
                out.add("Delivery command: run for package "+c.value("package")+" and "+c.value("recipient")+", but the payment notice is missing.");
            }
            tx.find("tebex_reversal",transaction).ifPresent(r->out.add("Reversed: "+r.value("reason")+"."));
            for(var purchase:tx.scan("commerce_purchase")){
                if(!purchase.value("provider").equals("tebex")||!purchase.value("transaction").equals(transaction))continue;
                recipients.add(purchase.value("recipient"));
                out.add("Purchase: "+purchase.value("state")+(purchase.value("reason").isEmpty()?"":" ("+purchase.value("reason")+")")+" for "+purchase.value("recipient")+".");
                for(String receipt:purchase.value("grants").split("\n")){
                    if(receipt.isEmpty())continue;
                    var grant=tx.find("grant",key(receipt));
                    if(grant.isEmpty()){out.add("  Grant "+receipt+": missing.");continue;}
                    var g=grant.get();
                    boolean indexed=tx.find("owner_rank_grants",g.value("owner")).map(r->r.value("keys").lines().anyMatch(g.key()::equals)).orElse(false);
                    out.add("  Grant "+g.value("content")+" to "+g.value("owner")+(g.value("revoked").equals("true")?", revoked":", active")
                        +(g.value("until").isEmpty()?"":", until "+g.value("until"))
                        +(g.value("content").startsWith(SupporterRanks.RANK_PREFIX)||g.value("content").startsWith(SupporterRanks.STEP_PREFIX)?(indexed?", in the rank index":", missing from the rank index"):"")+".");
                }
            }
            for(String recipient:recipients){
                Owner owner;try{owner=Owner.parse(recipient);}catch(RuntimeException bad){continue;}
                if(owner.kind()!=Owner.Kind.PLAYER)continue;
                String id=owner.id().toString();
                out.add(recipient+": "+(tx.find("account",id).isEmpty()?"has never joined.":"has an account.")
                    +" Ranks recorded: "+tx.find(RankService.NAMESPACE,id).map(r->String.join(", ",r.fields().keySet())).filter(t->!t.isEmpty()).orElse("none")+".");
            }
            return List.copyOf(out);
        });
    }
    public boolean hasPending(){return store.transaction(tx->!candidates(tx,1).isEmpty()||!controls(tx,1).isEmpty());}
    public record Review(String transaction,String packageId,String reason){}
    public List<Review> reviews(){return store.transaction(tx->tx.scan("tebex_review").stream().map(r->new Review(r.value("transaction"),r.value("package"),r.value("reason"))).toList());}
    public void stageSubscriptionControl(String reference,String state,Instant at,String eventId){
        text(reference,"subscription reference",160);text(eventId,"provider event",160);Objects.requireNonNull(at);require(Set.of("CANCEL_REQUESTED","CANCEL_ABORTED","ENDED").contains(state),INVALID_INPUT,"Invalid subscription control");
        store.transaction(tx->{String id=key(reference);var previous=tx.find("tebex_sub_control",id);if(previous.isPresent()&&Instant.parse(previous.get().value("at")).isAfter(at))return null;
            if(state.equals("ENDED")){String sid=key("tebex",reference);var ended=tx.find("subscription_end",sid);if(ended.isEmpty()||Instant.parse(ended.get().value("at")).isBefore(at))tx.save("subscription_end",sid,ended.map(TransactionalStore.Row::revision).orElse(0L),fields("at",at));}
            tx.save("tebex_sub_control",id,previous.map(TransactionalStore.Row::revision).orElse(0L),fields("reference",reference,"state",state,"at",at,"event",eventId));return null;});
    }
    private List<TransactionalStore.Row> controls(TransactionalStore.Transaction tx,int limit){
        var controls=tx.scan("tebex_sub_control");
        tx.findAll("tebex_control_done",controls.stream().map(r->key(r.value("event"))).toList());
        tx.findAll("subscription",controls.stream().map(r->key("tebex",r.value("reference"))).toList());
        return controls.stream().filter(r->tx.find("tebex_control_done",key(r.value("event"))).isEmpty()&&tx.find("subscription",key("tebex",r.value("reference"))).isPresent()).limit(limit).toList();
    }
    private void reconcileControls(int limit){
        var controls=store.transaction(tx->controls(tx,limit));
        for(var control:controls){commerce.applySubscriptionControl("tebex",control.value("reference"),control.value("state"),Instant.parse(control.value("at")),"tebex:"+control.value("event"));
            store.transaction(tx->{String id=key(control.value("event"));if(tx.find("tebex_control_done",id).isEmpty())tx.save("tebex_control_done",id,0,fields("state","APPLIED"));return null;});}
    }
    public void reverseTransaction(String transaction,String reason){
        commerce.reverseTebexTransaction(transaction,reason);
    }
    private static Instant instant(String value){return value.isEmpty()?null:Instant.parse(value);}
}
