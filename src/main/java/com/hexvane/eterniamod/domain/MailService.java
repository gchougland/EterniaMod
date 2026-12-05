package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class MailService extends DomainSupport {
    public static final UUID POSTMASTER = new UUID(0, 0);

    Instant plotReminder(TransactionalStore.Transaction tx, UUID recipient, Owner owner, Instant activity) {
        String id = key("inactive-plot-reminder", owner.key(), recipient.toString(), activity.toString());
        var existing = tx.find("mail", id);
        if (existing.isPresent()) return Instant.parse(existing.get().value("at"));
        boolean guild = owner.kind() == Owner.Kind.GUILD;
        String body = guild
            ? "Any guild member can sign in within 15 days to keep your guild estate in place. After that it may be packed for your guild."
            : "Sign in within 15 days to keep your housing plots in place. After that they may be packed for you to place again.";
        Instant sent = clock.instant();
        tx.save("mail", id, 0, fields("sender", POSTMASTER, "recipient", recipient, "subject",
            guild ? "Your guild estate" : "Your housing plots", "body", body, "attachments", "",
            "claimed", true, "read", false, "archived", false, "at", sent));
        committed(recipient, id, true);
        return sent;
    }
    public record Message(String id,UUID sender,UUID recipient,String subject,String body,List<String> attachments,boolean claimed,boolean read,Instant sentAt) {public Message{attachments=List.copyOf(attachments);}}
    private final EscrowService escrow;
    MailService(TransactionalStore s,Clock c,Supplier<UUID> i,EscrowService escrow){super(s,c,i);this.escrow=escrow;}
    /** Told about each letter that becomes unread or read, after its change commits. Calls must be quick and in memory. */
    public interface UnreadListener { void unread(UUID recipient,String letter); void read(UUID recipient,String letter); }
    private volatile UnreadListener unreadListener;
    /** One listener at a time; null removes it. */
    public void onUnreadChanged(UnreadListener listener){unreadListener=listener;}
    private void committed(UUID recipient,String letter,boolean unread){
        var listener=unreadListener;if(listener==null)return;
        Runnable tell=()->{if(unread)listener.unread(recipient,letter);else listener.read(recipient,letter);};
        if(store instanceof com.hexvane.eterniamod.persistence.BatchedStore batched)batched.afterCommit(tell);else tell.run();
    }
    public Message send(UUID sender,UUID recipient,String subject,String body,List<String> attachments,String receiptId) {
        text(subject,"mail subject",100);text(body,"mail body",2000);attachments=List.copyOf(attachments);
        require(attachments.size()<=5&&new HashSet<>(attachments).size()==attachments.size(),INVALID_INPUT,"At most five distinct attachment stacks");
        List<String> items=attachments;
        record SendResult(Message message, boolean created) {}
        var sent=store.transaction(tx->{var input=fields("sender",sender,"recipient",recipient,"subject",subject,"body",body,"attachments",String.join("\n",items));
            String id=key(receiptId);if(!receipt(tx,"mail_receipt",receiptId,input))return new SendResult(message(row(tx,"mail",id)),false);
            row(tx,"account",sender.toString());row(tx,"account",recipient.toString());
            require(tx.find("mail_block",recipient+":"+sender).filter(r->r.value("blocked").equals("true")).isEmpty(),FORBIDDEN,"Recipient does not accept this sender");
            require(playerLetterCount(tx,recipient)<20,CAPACITY,"Recipient mailbox is full");
            for(String item:items){var r=escrow.holdIn(tx,item,Owner.player(sender),"mail:"+id);require(Boolean.parseBoolean(r.value("transferable")),FORBIDDEN,"Bound attachment cannot be mailed");}
            input.putAll(fields("claimed",items.isEmpty(),"read",false,"archived",false,"at",clock.instant()));return new SendResult(message(tx.save("mail",id,0,input)),true);});
        if(sent.created())committed(recipient,sent.message().id(),true);
        return sent.message();
    }
    /**
     * Everything {@link #send} would refuse that does not depend on the attachments, checked before any item leaves the
     * sender's inventory: the subject and message, a blocked sender, a full mailbox, too many stacks.
     */
    public void checkSend(UUID sender,UUID recipient,String subject,String body,int stacks) {
        text(subject,"mail subject",100);text(body,"mail body",2000);
        require(stacks>=0&&stacks<=5,INVALID_INPUT,"At most five distinct attachment stacks");
        require(!sender.equals(recipient),INVALID_INPUT,"You cannot send a letter to yourself");
        store.transaction(tx->{
            require(tx.find("mail_block",recipient+":"+sender).filter(r->r.value("blocked").equals("true")).isEmpty(),FORBIDDEN,"That player does not accept letters from you");
            require(playerLetterCount(tx,recipient)<20,CAPACITY,"That player's mailbox is full");return null;});
    }
    private static long playerLetterCount(TransactionalStore.Transaction tx, UUID recipient) {
        return tx.scan("mail").stream().filter(r -> r.value("recipient").equals(recipient.toString())
            && !r.value("archived").equals("true") && !r.value("sender").equals(POSTMASTER.toString())).count();
    }
    public List<Message> inbox(UUID recipient){return store.transaction(tx->tx.scan("mail").stream().filter(r->r.value("recipient").equals(recipient.toString())&&!r.value("archived").equals("true")).map(MailService::message).toList());}
    /** Everyone with at least one unread letter still in their mailbox. */
    public Set<UUID> recipientsWithUnread(){return new HashSet<>(unreadLetters().keySet());}
    /** Every unread letter still in a mailbox, by recipient. One full read of the mail; never call it on a world thread. */
    public Map<UUID,Set<String>> unreadLetters(){return store.transaction(tx->{var out=new HashMap<UUID,Set<String>>();for(var r:tx.scan("mail"))if(!r.value("archived").equals("true")&&!r.value("read").equals("true"))out.computeIfAbsent(UUID.fromString(r.value("recipient")),k->new HashSet<>()).add(r.key());return out;});}
    public List<Message> sent(UUID sender){return store.transaction(tx->tx.scan("mail").stream().filter(r->r.value("sender").equals(sender.toString())).map(MailService::message).toList());}
    public void markRead(UUID recipient,String id){store.transaction(tx->{var r=recipient(tx,recipient,id);save(tx,r,"read",true);return null;});committed(recipient,id,false);}
    /** Moves a letter's attachments to the recipient's deliveries and returns those deliveries, in attachment order. */
    public List<EscrowService.Delivery> claimDeliveries(UUID recipient,String id){var out=store.transaction(tx->claimIn(tx,recipient,id));committed(recipient,id,false);return out;}
    /** Marks a letter read without taking its attachments. */
    public void markOpened(UUID recipient,String id){store.transaction(tx->{var r=recipient(tx,recipient,id);if(!r.value("read").equals("true"))save(tx,r,"read",true);return null;});committed(recipient,id,false);}
    public void claim(UUID recipient,String id){store.transaction(tx->{claimIn(tx,recipient,id);return null;});committed(recipient,id,false);}
    public void claimAll(UUID recipient){
        List<String> claimed=store.transaction(tx->{var ids=new ArrayList<String>();for(var r:tx.scan("mail"))if(r.value("recipient").equals(recipient.toString())&&!r.value("claimed").equals("true")){claimIn(tx,recipient,r.key());ids.add(r.key());}return ids;});
        for(String id:claimed)committed(recipient,id,false);
    }
    private List<EscrowService.Delivery> claimIn(TransactionalStore.Transaction tx,UUID recipient,String id){
        var r=recipient(tx,recipient,id);
        if(r.value("claimed").equals("true")){
            if(!r.value("read").equals("true"))save(tx,r,"read",true);
            return List.of();
        }
        var out=new ArrayList<EscrowService.Delivery>();
        for(String item:items(r)){var stock=row(tx,"escrow",item);out.add(escrow.deliverHeldIn(tx,item,"mail:"+id,Owner.player(recipient),stock.number("remaining"),"mail:"+id+":"+item));}
        save(tx,r,"claimed",true,"read",true);return out;
    }
    public void archive(UUID recipient,String id){store.transaction(tx->{var r=recipient(tx,recipient,id);require(r.value("claimed").equals("true"),INVALID_STATE,"Claim attachments before archiving");save(tx,r,"archived",true);return null;});committed(recipient,id,false);}
    public void returnAttachments(UUID recipient,String id){
        store.transaction(tx->{var r=recipient(tx,recipient,id);require(!r.value("claimed").equals("true"),INVALID_STATE,"Attachments already claimed");Owner sender=Owner.player(UUID.fromString(r.value("sender")));
            for(String item:items(r)){var stock=row(tx,"escrow",item);escrow.deliverHeldIn(tx,item,"mail:"+id,sender,stock.number("remaining"),"mail-return:"+id+":"+item);}save(tx,r,"claimed",true,"read",true,"archived",true);return null;});
        committed(recipient,id,false);
    }
    public void block(UUID recipient,UUID sender,boolean blocked){store.transaction(tx->{String id=recipient+":"+sender;var old=tx.find("mail_block",id);tx.save("mail_block",id,old.map(TransactionalStore.Row::revision).orElse(0L),fields("blocked",blocked));return null;});}
    private static TransactionalStore.Row recipient(TransactionalStore.Transaction tx,UUID recipient,String id){var r=row(tx,"mail",id);require(r.value("recipient").equals(recipient.toString()),FORBIDDEN,"Message belongs to another recipient");return r;}
    private static List<String> items(TransactionalStore.Row r){return r.value("attachments").isEmpty()?List.of():List.of(r.value("attachments").split("\n"));}
    private static Message message(TransactionalStore.Row r){return new Message(r.key(),UUID.fromString(r.value("sender")),UUID.fromString(r.value("recipient")),r.value("subject"),r.value("body"),items(r),Boolean.parseBoolean(r.value("claimed")),Boolean.parseBoolean(r.value("read")),Instant.parse(r.value("at")));}
}
