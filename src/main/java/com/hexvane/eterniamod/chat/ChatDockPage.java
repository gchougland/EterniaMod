package com.hexvane.eterniamod.chat;

import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;
import javax.annotation.Nonnull;

/**
 * The open chat dock: channel tabs, the log, the message box and the emote grid. Sending closes it, as the game's
 * own chat does. Lines that arrive while it is open are added to the log without rebuilding the page.
 */
final class ChatDockPage extends EterniaInteractiveCustomUIPage<ChatDockPage.Data> {
    private final ChatDock dock;
    private ChatChannel channel;
    private boolean emotes;
    private boolean settingsOpen;
    private String draft = "";
    private final java.util.Set<String> accepting = new java.util.HashSet<>();
    private int rows;
    private long renderedThrough;
    /** What the command suggestions last showed, so typing that changes nothing sends nothing. */
    private String hintsShown = "";

    ChatDockPage(ChatDock dock, PlayerRef player, ChatChannel channel) {
        super(player, CustomPageLifetime.CanDismiss, Data.CODEC);
        this.dock = dock;
        this.channel = channel;
    }

    @Override protected Object shownPart() { return java.util.List.of(channel, emotes, settingsOpen); }
    @Override
    public void draw(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder c, @Nonnull UIEventBuilder e, @Nonnull Store<EntityStore> store) {
        var history = dock.history(playerRef.getUuid());
        var lines = history.lines();
        renderedThrough = history.received();
        var answered = dock.answered(playerRef.getUuid());
        long now = System.currentTimeMillis();
        commands(c, channel, emotes, draft, lines, answered, now,dock.display(playerRef.getUuid()));
        settingsVisibility(c);
        bind(e,CustomUIEventBindingType.Activating,"#SettingsToggle","Settings","");
        bind(e,CustomUIEventBindingType.Activating,"#SettingsClose","CloseSettings","");
        bind(e,CustomUIEventBindingType.Activating,"#FontOption","Font","");
        bind(e,CustomUIEventBindingType.Activating,"#FadeOption","Fade","");
        rows = lines.size();
        for (int i = 0; i < lines.size(); i++) bindInvite(e, i, lines.get(i), answered, now);
        for (ChatChannel option : ChatChannel.values()) {
            if (option != channel) bind(e, CustomUIEventBindingType.Activating, "#Tab" + cap(option), "Channel", option.id());
        }
        bind(e, CustomUIEventBindingType.Activating, "#DockSend", "Send", "");
        bind(e, CustomUIEventBindingType.Validating, "#DockInput", "Send", "");
        bind(e, CustomUIEventBindingType.ValueChanged, "#DockInput", "Typed", "");
        var hints = CommandHints.hints(playerRef, draft);
        hintsShown = key(hints);
        hints(c, e, hints);
        bind(e, CustomUIEventBindingType.Activating, "#EmoteToggle", "Emotes", "");
        for (int i = 0; i < ChatEmotes.NAMES.size(); i++) {
            bind(e, CustomUIEventBindingType.Activating, "#EmoteGrid[" + i + "]", "Emote", ChatEmotes.NAMES.get(i));
        }
    }

    /** Everything the page shows for a state. Package private so the render check sends exactly this. */
    static void commands(UICommandBuilder c, ChatChannel channel, boolean emotes, String draft, List<ChatLine> lines) {
        commands(c, channel, emotes, draft, lines, java.util.Set.of(), System.currentTimeMillis());
    }

    static void commands(UICommandBuilder c, ChatChannel channel, boolean emotes, String draft, List<ChatLine> lines,
                         java.util.Set<String> answered, long now) {
        commands(c,channel,emotes,draft,lines,answered,now,ChatPreferences.Display.DEFAULT);
    }

    private static void commands(UICommandBuilder c,ChatChannel channel,boolean emotes,String draft,List<ChatLine> lines,
                                 java.util.Set<String> answered,long now,ChatPreferences.Display display) {
        c.append("EterniaMod/ChatDock.ui");
        c.set("#FontOption.Text","Font size: "+display.size().label);
        c.set("#FadeOption.Text","Fade: "+display.fade().label);
        c.set("#DockInput.Style.FontSize",display.size().pixels+1);
        c.set("#DockInput.PlaceholderStyle.FontSize",display.size().pixels+1);
        for (ChatChannel option : ChatChannel.values()) {
            boolean on = option == channel;
            c.set("#Tab" + cap(option) + ".Visible", !on);
            c.set("#Tab" + cap(option) + "On.Visible", on);
            c.set("#Chip" + cap(option) + ".Visible", on);
        }
        c.set("#DockInput.Value", draft);
        c.set("#EmotePanel.Visible", emotes);
        for (int i = 0; i < ChatEmotes.NAMES.size(); i++) {
            c.append("#EmoteGrid", "EterniaMod/ChatDockEmote.ui");
            c.setObject("#EmoteGrid[" + i + "] #EmotePic.Background",
                new PatchStyle(Value.of(ChatLines.ART + "Emote_" + ChatEmotes.NAMES.get(i) + ".png")));
        }
        for (int i = 0; i < lines.size(); i++) ChatLines.append(c, "#DockLog", i, lines.get(i), false, open(lines.get(i), answered, now),display.size());
    }

    /** The suggestion panel under the message box: the usage line for the command so far and up to six suggestions. */
    private static void hints(UICommandBuilder c, UIEventBuilder e, CommandHints.Result result) {
        c.clear("#DockHintList");
        c.set("#DockHints.Visible", !result.empty());
        c.set("#DockUsage.Visible", result.usage() != null);
        if (result.usage() != null) c.set("#DockUsage.TextSpans", result.usage());
        for (int i = 0; i < result.hints().size(); i++) {
            var hint = result.hints().get(i);
            String row = "#DockHintList[" + i + "]";
            c.append("#DockHintList", "EterniaMod/ChatDockHint.ui");
            c.set(row + " #HintCommand.Text", hint.label());
            c.set(row + " #HintText.TextSpans", hint.description());
            bind(e, CustomUIEventBindingType.Activating, row, "Hint", hint.completion());
        }
    }

    private String key(CommandHints.Result result) {
        StringBuilder key = new StringBuilder();
        for (var hint : result.hints()) key.append(hint.completion()).append('\n');
        if (result.usage() != null) key.append('|').append(draft, 0, Math.max(0, draft.lastIndexOf(' ') + 1));
        return key.toString();
    }

    /** World thread. Refreshes the suggestions for the text being typed, without rebuilding the page or touching the box. */
    private void typed() {
        var result = CommandHints.hints(playerRef, draft);
        String key = key(result);
        if (key.equals(hintsShown)) return;
        hintsShown = key;
        var c = new UICommandBuilder();
        var e = new UIEventBuilder();
        hints(c, e, result);
        sendWorldUpdate(c, e, false);
    }

    private static boolean open(ChatLine line, java.util.Set<String> answered, long now) {
        return line.isInvite() && line.invite().open(now, answered);
    }

    /** Accept and Decline on an invite line that still works. */
    private static void bindInvite(UIEventBuilder e, int index, ChatLine line, java.util.Set<String> answered, long now) {
        if (!open(line, answered, now)) return;
        String row = ChatLines.row(false,index);
        bind(e, CustomUIEventBindingType.Activating, row + " #InviteYes", "InviteAccept", line.invite().key());
        if (line.invite() instanceof ChatLine.PartyInvite) bind(e, CustomUIEventBindingType.Activating, row + " #InviteNo", "InviteDecline", line.invite().key());
    }

    private static void bind(UIEventBuilder e, CustomUIEventBindingType type, String selector, String action, String arg) {
        e.addEventBinding(type, selector,
            new EventData().append("Action", action).append("Arg", arg).append("@Text", "#DockInput.Value"), false);
    }

    private static String cap(ChatChannel channel) {
        return Character.toUpperCase(channel.id().charAt(0)) + channel.id().substring(1);
    }

    /** World thread. A line that arrived while the dock is open. */
    void onLines() {
        if (isDismissed()) return;
        var history = dock.history(playerRef.getUuid());
        long missing = history.received() - renderedThrough;
        if (missing == 0) return;
        if (missing > history.lines().size()) { rebuild(); return; }
        var c = new UICommandBuilder();
        var e = new UIEventBuilder();
        var incoming = history.lines().subList(history.lines().size() - (int)missing, history.lines().size());
        appendIncoming(c, e, rows, incoming, dock.answered(playerRef.getUuid()), System.currentTimeMillis(),
            dock.display(playerRef.getUuid()).size());
        rows += incoming.size();
        renderedThrough = history.received();
        // Rebuilds send immediately on this same thread. A queued delta could otherwise arrive after a rebuild.
        sendWorldUpdate(c,e,false);
    }

    static void appendIncoming(UICommandBuilder c, UIEventBuilder e, int index, List<ChatLine> incoming,
                               java.util.Set<String> answered, long now, ChatPreferences.Size size) {
        for (var line : incoming) {
            if (index >= ChatDock.HISTORY) c.remove(ChatLines.row(false, index - ChatDock.HISTORY));
            ChatLines.append(c, "#DockLog", index, line, false, open(line, answered, now), size);
            bindInvite(e, index, line, answered, now);
            index++;
        }
    }

    private void settingsVisibility(UICommandBuilder c) {
        c.set("#SettingsPanel.Visible",settingsOpen);
        c.set("#LogFrame.Visible",!settingsOpen);
        c.set("#EmotePanel.Visible",emotes);
    }

    private void showSettings(boolean open) {
        settingsOpen=open;
        if(open) emotes=false;
        var c=new UICommandBuilder();
        settingsVisibility(c);
        sendWorldUpdate(c,new UIEventBuilder(),false);
    }

    void refreshDisplay() { if(!isDismissed()) rebuild(); }

    void shut() { close(); }

    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Data data) {
        if (data.action == null || isDismissed()) return;
        store.getExternalData().getWorld().execute(() -> {
            if (!ref.isValid() || isDismissed()) return;
            var component = store.getComponent(ref, Player.getComponentType());
            if (component == null || component.getPageManager().getCustomPage() != this) return;
            if (data.text != null) draft = data.text;
            ChatService service = ChatService.get();
            switch (data.action) {
                case "Settings" -> showSettings(!settingsOpen);
                case "CloseSettings" -> showSettings(false);
                case "Font","Fade" -> { if(settingsOpen) dock.cycleDisplay(playerRef,data.action.equals("Font")); }
                case "Send" -> {
                    String typed = draft;
                    draft = "";
                    close();
                    // A line starting with / is a command, as in the game's own chat (alpha: /e housing went out as chat).
                    String command = ChatCommandLine.command(typed);
                    if (command != null) com.hypixel.hytale.server.core.command.system.CommandManager.get().handleCommand(playerRef, command);
                    else if (service != null && !typed.isBlank()) service.sendFromDock(playerRef, typed);
                }
                case "Channel" -> {
                    var picked = ChatChannel.parse(data.arg);
                    if (picked.isEmpty() || service == null) return;
                    service.switchFromDock(playerRef, picked.get()).thenAccept(now ->
                        ChatDock.onWorld(playerRef, (r, s) -> { channel = now; rebuild(); }));
                }
                case "InviteAccept", "InviteDecline" -> {
                    var actor = playerRef.getUuid();
                    var invite = dock.history(actor).lines().stream().filter(ChatLine::isInvite).map(ChatLine::invite)
                        .filter(i -> i.key().equals(data.arg) && i.open(System.currentTimeMillis(), dock.answered(actor)))
                        .findFirst().orElse(null);
                    if (invite == null) return;
                    if (!(invite instanceof ChatLine.PartyInvite partyInvite)) {
                        if (!data.action.equals("InviteAccept") || !accepting.add(invite.key())) return;
                        com.hexvane.eterniamod.socialui.GuildNotices.accept(actor, invite).whenComplete((result, error) ->
                            ChatDock.onWorld(playerRef, (r, s) -> {
                                accepting.remove(invite.key());
                                if (error == null && result.finished()) dock.markAnswered(actor, invite.key());
                                String message = error == null ? result.message() : "Could not accept right now. Please try again.";
                                if (!message.isEmpty()) playerRef.sendMessage(com.hypixel.hytale.server.core.Message.raw(message));
                                if (!isDismissed()) rebuild();
                            }));
                        return;
                    }
                    var party = partyInvite.party();
                    // The service is the real guard: a used or expired invite is refused there.
                    dock.markAnswered(playerRef.getUuid(), data.arg);
                    var answer = data.action.equals("InviteAccept")
                        ? com.hexvane.eterniamod.party.PartyActions.acceptParty(playerRef, party)
                        : com.hexvane.eterniamod.party.PartyActions.decline(playerRef, party);
                    answer.thenAccept(notice -> playerRef.sendMessage(com.hypixel.hytale.server.core.Message.raw(notice)));
                    rebuild();
                }
                case "Typed" -> typed();
                case "Hint" -> { if (data.arg != null && CommandHints.commandLine(data.arg)) { draft = data.arg; rebuild(); } }
                case "Emotes" -> { settingsOpen=false; emotes = !emotes; rebuild(); }
                case "Emote" -> { draft = ChatEmotes.add(draft, data.arg); rebuild(); }
                default -> { }
            }
        });
    }

    @Override
    public void onDismiss(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        super.onDismiss(ref, store);
        dock.closed(playerRef, this);
    }

    public static final class Data {
        public String action, arg, text;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add()
            .append(new KeyedCodec<>("Arg", Codec.STRING), (d, v) -> d.arg = v, d -> d.arg).add()
            .append(new KeyedCodec<>("@Text", Codec.STRING), (d, v) -> d.text = v, d -> d.text).add().build();
    }
}
