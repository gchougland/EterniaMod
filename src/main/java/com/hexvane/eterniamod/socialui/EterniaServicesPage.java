package com.hexvane.eterniamod.socialui;

import com.hexvane.eterniamod.prop.VanillaFurniture;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.collections.CollectionBootstrap;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hexvane.eterniamod.ui.UiPresentation;
import com.hexvane.eterniamod.ui.UiAnchors;
import com.hexvane.eterniamod.ui.ContentImages;
import com.hexvane.eterniamod.ui.CollectionInventory;
import com.hexvane.eterniamod.ui.CurrencyUi;
import com.hexvane.eterniamod.ui.JournalChrome;
import com.hexvane.eterniamod.setup.HubNpcIdentity;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javax.annotation.Nonnull;

/** Native service UI. View state is server-owned and all domain I/O runs away from the world tick. */
public final class EterniaServicesPage extends EterniaInteractiveCustomUIPage<EterniaServicesPage.Data> {
    public enum Section {
        GREETER("Welcome"), HOUSING("Housing"), GUILD("Guild"), FRIENDS("Friends"), PARTY("Party"), MAIL("Mailbox"), SHOP("Player shops"),
        QUESTS("Quests"), SEASON("Season Passes"), COLLECTION("Collection"), STORE("Crown Store"), WORLDS("Worlds"), COMING_SOON("Minigames"), RULES("Rules of the realm"), NEWS("Town news");
        final String title;
        Section(String title) { this.title = title; }
    }
    /** Where the page was opened: the Journal (personal sections, anywhere) or one Hub NPC's own desk. */
    public enum Desk {
        JOURNAL(null, null, List.of(Section.COLLECTION, Section.QUESTS, Section.SEASON, Section.GUILD, Section.FRIENDS, Section.PARTY, Section.HOUSING, Section.STORE),
            Set.of(SocialUiActions.Action.HOUSING_INVENTORY, SocialUiActions.Action.ITEM_DESK)),
        GUIDE(HubNpcIdentity.GREETER, "worlds", List.of(Section.GREETER), Set.of()),
        STEWARD(HubNpcIdentity.HOUSING, "housing", List.of(Section.HOUSING), Set.of(SocialUiActions.Action.HOUSING_CLAIM, SocialUiActions.Action.HOUSING_MANAGE,
            SocialUiActions.Action.HOUSING_INVENTORY, SocialUiActions.Action.ARCHITECT_LEDGER)),
        MARSHAL(HubNpcIdentity.GUILD, "guild", List.of(Section.GUILD), Set.of(SocialUiActions.Action.GUILD_HOUSING)),
        BROKER(HubNpcIdentity.SHOP, "market", List.of(Section.SHOP), Set.of(SocialUiActions.Action.SHOP_MANAGE, SocialUiActions.Action.ITEM_DESK, SocialUiActions.Action.TRADE_DESK)),
        GAMES(HubNpcIdentity.MINIGAME, "games", List.of(Section.COMING_SOON), Set.of()),
        GATEHOUSE(HubNpcIdentity.GATEHOUSE, "season", List.of(Section.SEASON), Set.of(SocialUiActions.Action.STORE_OPEN)),
        CRIER(HubNpcIdentity.NEWS, "board", List.of(Section.NEWS), Set.of()),
        ARMS(HubNpcIdentity.RULES, "charter", List.of(Section.RULES), Set.of());
        final HubNpcIdentity identity; final String emblem; final List<Section> sections; final Set<SocialUiActions.Action> actions;
        Desk(HubNpcIdentity identity, String emblem, List<Section> sections, Set<SocialUiActions.Action> actions) {
            this.identity = identity; this.emblem = emblem; this.sections = sections; this.actions = actions;
        }
        /** The desk a Hub NPC's role opens; sections without an NPC of their own belong to the Journal. */
        public static Desk forNpc(Section section) {
            return switch (section) { case GREETER, WORLDS -> GUIDE; case HOUSING -> STEWARD; case GUILD -> MARSHAL; case SHOP -> BROKER; case COMING_SOON -> GAMES; case SEASON -> GATEHOUSE; case RULES -> ARMS; case NEWS -> CRIER; default -> JOURNAL; };
        }
        /** The desk a menu shortcut in code reaches: personal sections open the Journal, trades open their NPC's desk. */
        public static Desk forShortcut(Section section) {
            return switch (section) { case SHOP -> BROKER; case COMING_SOON -> GAMES; default -> JOURNAL; };
        }
    }
    private static final int PAGE_SIZE = 6;
    private static final int CARDS_PER_ROW = 6;
    private static final List<String> EDITABLE_CAPABILITIES = List.of(
        "guild.view", "guild.chat", "board.read", "board.post", "board.moderate", "party.create", "member.invite", "member.remove", "member.role.assign",
        "housing.structure", "housing.palette", "housing.addition", "housing.prop.place", "housing.prop.move", "housing.prop.pack",
        GuildService.PLACE_STATIONS, GuildService.BOOST_STATIONS, GuildService.COLLECT_STATIONS, "housing.block.build", "housing.block.break", "housing.road.manage", "inventory.deposit", "inventory.reserve_for_build", "inventory.withdraw",
        "shop.manage", "mail.attachments.claim", "treasury.deposit", "treasury.withdraw", "housing.door.use", "housing.bench.use",
        "housing.container.open", "convenience.use", "housing.visit", "audit.view", "treasury.crowns.spend",
        "wild.claim", "wild.build", "wild.containers", "wild.use");
    private final SocialUiBootstrap.Registration registration;
    private final EterniaServices services;
    private final UUID actor;
    private final Map<String, String> allowedActions = new HashMap<>();
    private final String pageReceipt = UUID.randomUUID().toString();
    private long operationNumber;
    private final Desk desk;
    private Section section;
    private boolean deskHome;
    /** Collection content shown in the 3D viewer beside the cards; empty when the viewer is closed. */
    private String previewContent = "";
    /** The model for a pet, mount or wearable in that viewer; houses and decorations are found by their id. */
    private com.hypixel.hytale.protocol.Model previewModel;
    private String mode = "";
    /** The Commands category: the group shown when nothing is searched. */
    private CommandCatalog.Group commandGroup = CommandCatalog.Group.TRAVEL;
    /** The commands this player may run, asked of the game once each time the Commands view is built. */
    private List<CommandCatalog.Entry> allowedCommands = List.of();
    /** Pet menu: the filter (all, yours, find) and the pet shown large. */
    private String collectionSearch = "";
    private String petFilter = "all", petSelected = "";
    private String focus = "";
    private String one = "", two = "", three = "";
    private Set<String> draftCapabilities;
    private int page;
    private long generation;
    private boolean busy;
    private boolean initialLoad = true;
    private boolean trackerVisible = true;
    /** What a tick box does while it is ticked. */
    private static final Set<String> TICKED_ROUTES = Set.of("quest_unpin:", "town_untrack:", "quest_hud_hide");
    private String status = "Loading your account…";
    private View view = View.empty("Loading", "Retrieving current account records.");
    private Pending pending;
    /** Kept while the next view loads, so the side tabs hold still. */
    private SeasonNav seasonNav = new SeasonNav("", false, false);

    /** Opens straight onto the guild role list; the rest of the guild screen is {@link GuildPage}. */
    EterniaServicesPage startInGuildRoles() { mode = "roles"; return this; }

    EterniaServicesPage(PlayerRef player, SocialUiBootstrap.Registration registration, Desk desk, Section section, boolean deskHome) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.registration = registration; this.services = registration.services; this.actor = player.getUuid();
        this.desk = desk; this.section = desk.sections.contains(section) ? section : desk.sections.getFirst(); this.deskHome = deskHome && desk.identity != null;
        this.preview = new com.hexvane.eterniamod.ui.PrefabCardPreview(player);
    }

    void restore(SocialUiBootstrap.Location location) {
        mode=location.mode(); focus=location.focus(); page=location.page(); collectionSearch=location.search();
    }

    boolean isJournal() { return desk == Desk.JOURNAL; }
    void closeJournal() { close(); }

    @Override protected Object shownPart() { return java.util.Arrays.asList(section, deskHome); }
    @Override protected String listArea() { return "#ServicesBody"; }
    @Override protected Object shownList() { return java.util.Arrays.asList(mode, focus, commandGroup, petFilter, collectionSearch, page); }
    @Override public void draw(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder commands,
        @Nonnull UIEventBuilder events, @Nonnull Store<EntityStore> store) {
        commands.append("EterniaMod/ServicesPage.ui");bindHome(events);showWallet(commands,ref,store);
        allowedActions.clear();
        boolean journal = desk == Desk.JOURNAL;
        if(journal) registration.locations.put(actor,new SocialUiBootstrap.Location(section.name(),mode,focus,page,collectionSearch));
        if (journal) JournalChrome.header(commands, "Journal", "Journal", null);
        else JournalChrome.header(commands, desk.identity.characterName(), desk.identity.profession(), desk.emblem);
        commands.set("#JournalShortcut.Visible", !journal);
        commands.set("#HintJournal.Visible", !journal);
        commands.set("#HintCloseText.TextSpans", Message.raw(journal ? "Close" : "Goodbye"));
        boolean backToDesk = desk.identity != null && !deskHome;
        commands.set("#Return.Visible", backToDesk || hasReturnPage());
        bind(events, "#Return", backToDesk ? "desk_home" : "return_parent");
        bind(events, "#Close", "close");
        if (journal) for (int i = 0; i < desk.sections.size(); i++) {
            Section entry = desk.sections.get(i);
            bind(events, JournalChrome.navTab(commands, i, tabLabel(entry), sectionIcon(entry), entry == section, busy), "nav:" + entry.name());
        }
        // Adventure Records open in their own page, after the Journal's sections.
        if (journal) bind(events, JournalChrome.navTab(commands, desk.sections.size(), "Records", "board", false, busy), "records");
        // Production opens in its own page too.
        if (journal) bind(events, JournalChrome.navTab(commands, desk.sections.size() + 1, "Production", "storage", false, busy), "home_production");
        if (deskHome) { buildDeskHome(commands, events, ref, store); return; }
        commands.append("#ServicesBody", "EterniaMod/" + layout() + ".ui");
        JournalChrome.section(commands, sectionName(section), sectionIcon(section), sectionNote(section));
        List<Row> rows = pending == null ? view.rows : List.of();
        boolean searchable = section == Section.COLLECTION && pending == null && !commandsMode() && !mode.equals("pet") && !ranksMode();
        if (searchable) {
            commands.set("#CollectionSearch.Visible",true);
            commands.append("#CollectionSearch","EterniaMod/CatalogSearch.ui");
            commands.set("#SearchText.Value",collectionSearch);
            bind(events,"#SearchApply","collection_search");
            bind(events,"#SearchClear","collection_search_clear");
            if (!collectionSearch.isEmpty() && !petMenu()) {
                String query = collectionSearch.toLowerCase(Locale.ROOT);
                if (mode.equals("decorations") && !VanillaFurniture.sets().containsKey(focus)) {
                    var matches = new ArrayList<>(rows);
                    VanillaFurniture.sets().forEach((set,pieces) -> {
                        for (var piece : pieces) if (piece.displayName().toLowerCase(Locale.ROOT).contains(query))
                            matches.add(Row.card(piece.displayName(), UiPresentation.friendlyId(set), homeHexWorld ? "Place" : "",
                                homeHexWorld ? "home_place_prop:p:"+piece.id() : "", piece.collectionImage()));
                    });
                    rows = matches;
                }
                rows = rows.stream().filter(row -> !row.contentId.isEmpty() && (!titleList() || row.goal.equals("title"))
                    && row.text.toLowerCase(Locale.ROOT).contains(query)).toList();
                if (rows.isEmpty()) rows = List.of(Row.info("No items match your search in this category."));
            }
        }
        int pageSize = visiblePageSize();
        com.hexvane.eterniamod.ui.MenuPagination.sidebar(commands, rows.size(), pageSize);
        commands.set("#Previous.Disabled",busy || pending!=null || page==0);
        commands.set("#Next.Disabled",busy || pending!=null || (page+1)*pageSize>=rows.size());
        commands.set("#Pagination.Text", "Page " + (page+1) + " / " + Math.max(1,(rows.size()+pageSize-1)/pageSize));
        boolean showTrackerSetting = section == Section.QUESTS && !deskHome && pending == null;
        commands.set("#TrackerSetting.Visible", showTrackerSetting);
        if (showTrackerSetting) {
            commands.set("#ShowQuests.Value", trackerVisible);
            commands.set("#ShowQuests.Disabled", busy);
            bind(events, "#ShowQuests", trackerVisible ? "quest_hud_hide" : "quest_hud_show");
        }
        bind(events,"#Previous","previous");bind(events,"#Next","next");
        var tabs=tabs().stream().filter(tab->allowed(tab.route)).toList();commands.set("#Tabs.Visible",pending==null&&!tabs.isEmpty());
        for(int i=0;i<tabs.size();i++){var tab=tabs.get(i);bind(events,JournalChrome.sideTab(commands,i,tab.label,tab.icon,tab.selected,busy),tab.route);}
        commands.set("#SectionTitle.TextSpans", Message.raw(pending == null ? view.title : "Confirm action"));
        commands.set("#Description.TextSpans", Message.raw(pending == null ? view.description : pending.explanation));
        commands.setObject("#Description.Anchor",UiAnchors.heightWithBottom(Math.max(50,UiPresentation.wrappedHeight(pending==null?view.description:pending.explanation,section==Section.COLLECTION&&!previewContent.isEmpty()?820:1400,24)),8));
        // Hidden while a choice is confirmed, so the list comes back where it was.
        if (Set.of("ServicesCollection", "ServicesDirectory", "ServicesOverview", "ServicesRoster").contains(layout()))
            commands.set("#Rows.Visible", pending == null);
        int start = Math.min(page * pageSize, rows.size());
        int end = Math.min(start + pageSize, rows.size());
        String footer = busy ? "Working…" : status;
        if (section == Section.GREETER && pending == null && footer.isEmpty() && end > start) {
            footer = "Scroll for more tips. Talk to Prowl and choose Getting started to read them again.";
        } else if ((footer.isEmpty() || (section == Section.QUESTS && !busy)) && pending == null && !commandsMode() && !petMenu() && view.season == null
            && !(searchable && !collectionSearch.isEmpty()) && end > start) {
            footer = (footer.isEmpty() ? "" : footer + "  ") + "Showing " + (start + 1) + " to " + end + " of " + rows.size();
        }
        // An open pass fills the page, so a message takes the line under the title instead of squeezing the panels.
        boolean messageAbove = pending == null && view.season != null && view.season.focus() != null;
        if (messageAbove && !footer.isEmpty()) commands.set("#Description.TextSpans", Message.raw(footer));
        commands.set("#Status.TextSpans", Message.raw(messageAbove ? "" : footer));
        int offset = 0;
        if (pending == null && mode.equals("commands") && section == Section.COLLECTION) { commandGroups(commands, events); offset = 1; }
        if (pending == null && ranksMode()) { RankMenu.tabs(commands, RankMenu.open(focus), busy, (selector, route) -> bind(events, selector, route)); offset = 1; }
        for (int i = start; i < end; i++) {
            Row row = rows.get(i);
            if(titleList()&&row.goal.startsWith("title")){titleRow(commands,events,"#Rows["+(i-start)+"]",row);continue;}
            if(collectionGrid()&&!row.contentId.isEmpty()) {
                int perRow=cardsPerRow();int card=(i-start)%perRow;String grid="#Rows["+((i-start)/perRow+offset)+"]";
                if(card==0){
                    commands.append("#Rows","EterniaMod/CollectionCardRow.ui");
                    for(int slot=0;slot<CARDS_PER_ROW;slot++){
                        commands.set(grid+" #Slot"+slot+".Visible",slot<perRow&&i+slot<rows.size());
                    }
                }
                String tile=grid+" #Card"+card;ContentImages.row(commands,tile,row.contentId);
                commands.set(tile+" #CardName.Text",row.text);commands.set(tile+" #CardDetail.Text",row.goal);
                boolean cardAction=!row.label.isEmpty()&&(row.route.isEmpty()||allowed(row.route));commands.set(tile+" #RowAction.Text",row.label);commands.set(tile+" #RowAction.Visible",cardAction);
                commands.set(tile+" #RowAction.Disabled",busy||row.route.isEmpty());
                if(cardAction&&!row.route.isEmpty())bind(events,tile+" #RowAction",row.route);
                continue;
            }
            String selector = "#Rows[" + (i - start + offset) + "]";
            if(!row.cells.isEmpty()) {commands.append("#Rows","EterniaMod/RewardLevel.ui");commands.set(selector+" #Level.Text",row.text);
                for(int index=0;index<2;index++){Row cell=row.cells.get(index);String track=index==0?"Free":"Paid";ContentImages.row(commands,selector+" #"+track+"Reward",cell.contentId);commands.set(selector+" #"+track+"Name.Text",cell.text);commands.set(selector+" #"+track+"Action.Text",cell.label);commands.set(selector+" #"+track+"Action.Visible",!cell.label.isEmpty());commands.set(selector+" #"+track+"Action.Disabled",busy||cell.route.isEmpty());if(!cell.route.isEmpty())bind(events,selector+" #"+track+"Action",cell.route);}continue;}
            if (row.route.startsWith("town_track:") || row.route.startsWith("town_untrack:")) {
                commands.append("#Rows", "EterniaMod/TownQuestRow.ui");
                commands.set(selector + " #RowText.Text", row.text);
                commands.set(selector + " #RowItem.ItemId", row.contentId);
                commands.set(selector + " #QuestPin.Value", row.route.startsWith("town_untrack:"));
                commands.set(selector + " #QuestPin.Disabled", busy);
                bind(events, selector + " #QuestPin", row.route);
                continue;
            }
            if (row.total > 0) {
                commands.append("#Rows", "EterniaMod/QuestRow.ui");
                commands.set(selector+" #RowText.Text", row.text);
                commands.set(selector+" #QuestGoal.Text", row.goal);
                commands.set(selector+" #QuestReward.Visible", row.xp > 0);
                if (row.xp > 0) commands.set(selector+" #QuestReward.Text", "+"+CurrencyUi.amount(row.xp)+" XP");
                commands.set(selector+" #CoinIcon.Visible", row.coins > 0);
                commands.set(selector+" #QuestCoins.Visible", row.coins > 0);
                if (row.coins > 0) commands.set(selector+" #QuestCoins.Text", CurrencyUi.amount(row.coins)+" Coins"+(row.count>=row.total?" received":" on completion"));
                commands.set(selector+" #QuestCount.Text", Math.min(row.count,row.total)+" / "+row.total+(row.count>=row.total?" · Complete":""));
                bar(commands,selector+" #QuestFill",selector+" #QuestRest",row.count,row.total);
                commands.set(selector+" #QuestTracking.Visible", !row.route.isEmpty());
                if (!row.route.isEmpty()) {
                    commands.set(selector+" #QuestPin.Value", row.route.startsWith("quest_unpin:"));
                    commands.set(selector+" #QuestPin.Disabled", busy);
                    bind(events, selector+" #QuestPin", row.route);
                }
                continue;
            }
            commands.append("#Rows", section==Section.MAIL?"EterniaMod/MailRow.ui":"EterniaMod/ServiceRow.ui");
            if(section!=Section.MAIL){ContentImages.row(commands,selector,row.contentId);CurrencyUi.price(commands,selector,row.coins," each");}
            commands.set(selector + " #RowText.TextSpans", commandsMode() && row.text.startsWith("/") && row.text.contains("\n")
                ? Message.join(Message.raw(row.text.substring(0, row.text.indexOf('\n'))).color("#f0d79a"), Message.raw(row.text.substring(row.text.indexOf('\n'))))
                : Message.raw(row.text));
            commands.set(selector + " #RowAction.TextSpans", Message.raw(row.label));
            boolean rowAction = !row.label.isEmpty() && (row.route.isEmpty() || allowed(row.route));
            commands.set(selector + " #RowAction.Visible", rowAction);
            commands.set(selector + " #RowAction.Disabled", busy || row.route.isEmpty());
            if(section!=Section.MAIL){int width=UiPresentation.buttonWidth(row.label);int body=layout().equals("ServicesOverview")?1160:layout().equals("ServicesRoster")&&Arrays.stream(view.fields).anyMatch(label->!label.isEmpty())?1080:1400;commands.setObject(selector+" #RowAction.Anchor",UiAnchors.serviceAction(width));commands.setObject(selector+".Anchor",UiAnchors.heightWithBottom(Math.max(76,UiPresentation.wrappedHeight(row.text,body-40-(row.coins>=0?176:0)-(row.contentId.isEmpty()?0:78)-(row.label.isEmpty()?0:width),23)+24),8));}
            else{int textHeight=Math.max(56,UiPresentation.wrappedHeight(row.text,436,23));commands.setObject(selector+" #RowText.Anchor",UiAnchors.heightWithBottom(textHeight,8));commands.setObject(selector+".Anchor",UiAnchors.heightWithBottom(textHeight+64,10));}
            if (rowAction && !row.route.isEmpty()) bind(events, selector + " #RowAction", row.route);
        }
        String[] labels = pending == null ? view.fields : new String[] {"", "", ""};
        if (section == Section.GREETER) commands.set("#FeaturePanel.Visible", false);
        boolean hasFields=Arrays.stream(labels).anyMatch(label->!label.isEmpty());commands.set("#Fields.Visible",hasFields);
        if(!Set.of("ServicesMail","ServicesRoster").contains(layout()))commands.setObject("#Fields.Anchor",UiAnchors.heightWithBottom(hasFields?(int)Arrays.stream(labels).filter(label->!label.isEmpty()).count()*50:0,10));
        if(section==Section.MAIL){commands.set("#Reader.Visible",!hasFields);commands.set("#Document.Text",pending==null?view.document:pending.explanation);commands.setObject("#Document.Anchor",UiAnchors.heightWithRight(Math.max(250,UiPresentation.wrappedHeight(view.document,820,25)),12));}
        if(layout().equals("ServicesOverview")){String feature=switch(section){case HOUSING->"Your own corner";case WORLDS->"The road awaits";case COMING_SOON->"More adventures ahead";default->"Welcome, adventurer";};commands.set("#FeatureTitle.Text",feature);commands.set("#FeatureText.Text",switch(section){case HOUSING->"A free plot, a home to personalize, and a place to return to after your adventures.";case WORLDS->"Public portals connect the Hub to the worlds beyond.";case COMING_SOON->"Minigames are coming soon. Your housing and season journeys are ready now.";default->"Prowl\nEternia Guide\n\nSettle in, find your guild, and start exploring.";});commands.setObject("#SectionArt.Background", new com.hypixel.hytale.server.core.ui.PatchStyle(com.hypixel.hytale.server.core.ui.Value.of("EterniaMod/Icons/"+(section==Section.WORLDS?"worlds":"housing")+".png")));}
        if(section==Section.SEASON){commands.set("#SeasonProgress.Visible",!focus.isEmpty()&&pending==null);commands.set("#ProgressLabel.Text",view.progressLabel);bar(commands,"#ProgressFill","#ProgressRest",view.progress,view.progressTotal);
            if(pending==null&&view.season!=null)SeasonHall.render(commands,view.season,(selector,route)->bind(events,selector,route),busy);}
        if(section==Section.HOUSING&&desk==Desk.JOURNAL){commands.set("#CollectionBanner.Visible",false);commands.set("#CollectionPreview.Visible",false);}
        if(section==Section.COLLECTION){commands.set("#CollectionBanner.Visible",false);commands.set("#CollectionSummary.Text",view.document);
            boolean viewer=!previewContent.isEmpty()&&pending==null;commands.set("#CollectionPreview.Visible",viewer);
            if(viewer){commands.set("#PreviewName.TextSpans",Message.raw(view.rows.stream().filter(row->row.contentId.equals(previewContent)).map(Row::text).findFirst().orElse(UiPresentation.contentName(previewContent))));bind(events,"#ClosePreview","collection_preview_close");}}
        if(petMenu()&&view.pets!=null){commands.set("#CollectionPreview.Visible",false);commands.set("#Actions.Visible",false);
            PetMenu.render(commands,view.pets,petFilter,petSelected,collectionSearch,(selector,route)->bind(events,selector,route),busy);}
        String[] values = {one, two, three};
        String[] ids = {"One", "Two", "Three"};
        for (int i = 0; i < 3; i++) {
            commands.set("#Field" + ids[i] + "Group.Visible", !labels[i].isEmpty());
            commands.set("#Field" + ids[i] + "Label.TextSpans", Message.raw(labels[i]));
            commands.set("#Field" + ids[i] + ".Value", values[i]);
            events.addEventBinding(CustomUIEventBindingType.ValueChanged, "#Field" + ids[i],
                EventData.of("@" + ids[i], "#Field" + ids[i] + ".Value"), false);
        }
        Button[] buttons = pending == null ? view.buttons : new Button[] {new Button("Confirm", "confirm"), new Button("Cancel", "cancel_confirmation"), Button.NONE};
        String[] buttonIds = {"#Primary", "#Secondary", "#Tertiary"};
        for (int i = 0; i < buttons.length; i++) {
            commands.set(buttonIds[i] + ".TextSpans", Message.raw(buttons[i].label));
            boolean shown = !buttons[i].label.isEmpty() && (buttons[i].route.isEmpty() || allowed(buttons[i].route));
            commands.set(buttonIds[i] + ".Visible", shown);
            commands.set(buttonIds[i] + ".Disabled", busy || buttons[i].route.isEmpty());
            if (shown && !buttons[i].route.isEmpty()) bind(events, buttonIds[i], buttons[i].route);
        }
        if(section==Section.SEASON)commands.set("#Status.Visible",!messageAbove&&!status.isEmpty());
        if(section==Section.SEASON)commands.set("#Actions.Visible",Arrays.stream(buttons).anyMatch(button->!button.label.isEmpty()&&(button.route.isEmpty()||allowed(button.route))));
        if (initialLoad) { initialLoad = false; store.getExternalData().getWorld().execute(()->{if(!isDismissed()&&ref.isValid())refresh(ref, store, "");}); }
    }

    private int cardsPerRow(){return previewContent.isEmpty()?CARDS_PER_ROW:4;}
    /** Every rebuild recreates the viewer, so the open prefab is sent again after it. */
    private final com.hexvane.eterniamod.ui.PrefabCardPreview preview;
    @Override protected void rebuild(){super.rebuild();if(isDismissed())return;boolean open=section==Section.COLLECTION&&!deskHome&&!previewContent.isEmpty();preview.show(open?previewContent:null,open?previewModel:null);}
    @Override public void onDismiss(@Nonnull Ref<EntityStore> ref,@Nonnull Store<EntityStore> store){preview.clear();super.onDismiss(ref,store);}
    private boolean collectionGrid(){return section==Section.COLLECTION&&!mode.equals("pet")&&!petMenu()&&!titleList()||section==Section.HOUSING&&desk==Desk.JOURNAL;}
    /** Pets get their own menu: cards beside a big picture of the chosen pet. */
    private boolean petMenu(){return section==Section.COLLECTION&&mode.equals("pets")&&pending==null;}
    /** What each supporter rank gives. The open rank is kept in {@code focus}. */
    private boolean ranksMode(){return section==Section.COLLECTION&&mode.equals("ranks");}
    /** Titles have no pictures of their own, so they show as a list in their chat colours instead of cards. */
    private boolean titleList(){return section==Section.COLLECTION&&mode.equals("titles");}
    /** Rows shown at once. The rules, inventories and collection grids show everything in one scrolling list. */
    private int visiblePageSize() {
        if (section == Section.QUESTS) return 10;
        if (section == Section.RULES || section == Section.GREETER) return Math.max(PAGE_SIZE, view.rows.size());
        boolean inventory = (section == Section.COLLECTION || section == Section.HOUSING)
            && (mode.equals("inventory") || collectionGrid() || titleList());
        return inventory ? Math.max(PAGE_SIZE, view.rows.size()) : PAGE_SIZE;
    }

    private String layout(){if(section==Section.HOUSING&&desk==Desk.JOURNAL)return "ServicesCollection";return switch(section){case GREETER,HOUSING,WORLDS,COMING_SOON->"ServicesOverview";case GUILD->"ServicesRoster";case MAIL->"ServicesMail";case SEASON->"ServicesSeason";case COLLECTION->"ServicesCollection";default->"ServicesDirectory";};}
    private List<Tab> tabs(){return switch(section){
        case GUILD->view.title.equals("Find your guild")||view.title.equals("Loading")?List.of():GuildPage.nav(0).stream().map(item->new Tab(item[0],
            switch(item[2]){case "roles"->"guild_roles";case "board"->"guild_board";default->"guildpage:"+item[2];},item[1],item[2].equals("roles")&&mode.startsWith("role"))).toList();
        case MAIL->List.of(new Tab("Inbox","back","mail",!mode.equals("compose")),new Tab("Write a letter","mail_compose","quests",mode.equals("compose")),new Tab("Deliveries","external:ITEM_DESK","parcel",false));
        case SEASON->{
            if(focus.isEmpty())yield List.of();
            boolean earning=mode.equals("xp")&&seasonNav.ways();
            var list=new ArrayList<Tab>(List.of(new Tab("Rewards","season_rewards","season",!mode.equals("quests")&&!earning),new Tab("Quests","season_quests","quests",mode.equals("quests"))));
            if(seasonNav.ways())list.add(new Tab("Ways to earn XP","season_xp","StatsJourney",earning));
            // With one pass there is no list to go back to.
            if(desk==Desk.GATEHOUSE)list.add(new Tab(seasonNav.only()?"Back to the desk":"All passes","desk_home","back",false));
            else if(!seasonNav.only())list.add(new Tab("All passes","back","back",false));
            yield list;
        }
        case COLLECTION->{
            String current=mode.isEmpty()?"houses":mode.equals("pet")?"pets":mode.startsWith("commands")?"commands":mode;
            String[][] categories={{"Houses","housing"},{"Modules","storage"},{"Decorations","furnishing"},{"Materials","palette"},{"Titles","title"},{"Wardrobe","wardrobe"},{"Pets","pet"},{"Mounts","mount"},{"Upgrades","addition"},{"Ranks","crown"},{"Commands","toolkit"}};
            List<Tab> list=new ArrayList<>();
            for(String[] category:categories){String id=category[0].toLowerCase(java.util.Locale.ROOT);list.add(new Tab(id.equals("modules") ? "Production stations" : category[0],"collection_view:"+id,category[1],id.equals(current)));}
            list.add(new Tab("About the beta","beta_notice","charter",false));
            yield list;
        }
        case HOUSING->{
            if(desk!=Desk.JOURNAL)yield List.of();
            String current=mode.isEmpty()?"home":mode;
            List<Tab> list=new ArrayList<>(List.of(new Tab("Your home","home_view:home","housing",current.equals("home")),new Tab("Production","home_production","storage",false)));
            if(homeAdventure)list.add(new Tab("Land in this world","home_view:wild","worlds",current.equals("wild")));
            if(homeHexWorld)list.addAll(List.of(new Tab("Houses","home_view:houses","housing",current.equals("houses")),
                new Tab("Production stations","home_view:modules","storage",current.equals("modules")),new Tab("Decorations","home_view:decorations","furnishing",current.equals("decorations")),new Tab("Palettes and paths","home_view:materials","palette",current.equals("materials"))));
            if(homeGuild){list.add(new Tab("Guild estate","home_view:guild","guild",current.equals("guild")));
                if(homeHexWorld){list.add(new Tab("Guild stations","home_view:guild_modules","storage",current.equals("guild_modules")));list.add(new Tab("Guild decorations","home_view:guild_decorations","furnishing",current.equals("guild_decorations")));}}
            yield list;
        }
        case SHOP->List.of(new Tab("Browse","back","market",true),new Tab("My shop","external:SHOP_MANAGE","storage",false),new Tab("Trade","external:TRADE_DESK","trade",false));
        default->List.of();};}
    private record Tab(String label,String route,String icon,boolean selected) {}
    // ---------- Home: the housing menu inside the Journal (layout D) ----------
    /** Journal Home. Side tabs: Your home, Houses, Decorations, Palettes and paths, and the guild estate when in a guild. */
    private View homeView(Input input, boolean hexWorld, boolean adventure) {
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        var membership = services.guilds().membership(actor).orElse(null);
        homeGuild = membership != null;
        String tab = input.mode.isEmpty() ? "home" : input.mode;
        boolean guildSide = tab.startsWith("guild") && membership != null;
        Owner owner = guildSide ? Owner.guild(membership.guildId()) : Owner.player(actor);
        String side = guildSide ? "g" : "p";
        if (tab.equals("wild")) return adventure ? wildView(membership != null) : plotView(plugin, owner, side, guildSide, hexWorld);
        if (!hexWorld && !tab.equals("home") && !tab.equals("guild"))
            return new View("Housing tools", "Go to a housing world to place houses, stations and decorations, or to paint your plot.",
                List.of(Row.info("Your Journal's Your home page has Go home, which takes you there.")), noFields(), buttons("","", "", "", "", ""), null);
        if(tab.endsWith("decorations") && VanillaFurniture.sets().containsKey(input.focus))
            return furnitureSet(input.focus,side);
        return switch (tab) {
            case "houses" -> new View("Houses", "Your house styles. Stand on your plot and press Place. Packing a house packs the decorations inside it too.",
                orNothing(houseCards(plugin, owner, side, true), "You do not own a house style yet."), noFields(), buttons("","", "", "", "", ""), null);
            case "decorations", "guild_decorations" -> new View(guildSide ? "Guild decorations" : "Decorations",
                guildSide ? "Shared by your guild. Stand on the guild estate or an attached member plot to place them." : "Stand on your plot and press Place. Packed decorations keep everything stored inside them.",
                orNothing(propCards(plugin, owner, side, false), "No decorations yet."), noFields(), buttons("","", "", "", "", ""), null);
            case "modules", "guild_modules" -> new View(guildSide ? "Guild production stations" : "Production stations",
                guildSide ? "Stand on a guild production hexagon to place a shared station." : "Stand on your production hexagon and choose Place.",
                orNothing(propCards(plugin, owner, side, true), "No production stations yet."), noFields(), buttons("","", "", "", "", ""), null);
            case "materials" -> new View("Palettes and paths", "Stand on your plot to paint the ground, shape terrain or change your house palette.",
                orNothing(materialCards(plugin, owner), "You do not own a palette or a path yet."), noFields(), buttons("","", "", "", "", ""), null);
            default -> plotView(plugin, owner, side, guildSide, hexWorld);
        };
    }

    /** Set while loading Home (off the world thread), read when the side tabs are drawn. */
    private volatile boolean homeGuild;
    /** Where the player stood when the page last loaded: housing tools show only in housing worlds, land claims only in adventure worlds. */
    private volatile boolean homeHexWorld, homeAdventure;

    private View wildView(boolean guildMember) {
        List<Row> rows = new ArrayList<>();
        rows.add(Row.card("Your land", "Claim hexagons to keep your builds and chests safe", "Open map", "home_wild:p", "eternia:plot/claim"));
        if (guildMember) rows.add(Row.card("Guild land", "Claim hexagons for your whole guild", "Open map", "home_wild:g", "eternia:plot/claim"));
        rows.add(Row.info("Claimed land costs Coins. Friends you add can build on your land, and guild members can build on guild land."));
        return new View("Land in this world", "Claim land in this adventure world.", rows, noFields(), buttons("","", "", "", "", ""), null);
    }

    private static List<Row> orNothing(List<Row> rows, String text) { return rows.isEmpty() ? List.of(Row.info(text)) : rows; }

    private View plotView(com.hexvane.eterniamod.EterniaModPlugin plugin, Owner owner, String side, boolean guild, boolean hexWorld) {
        String name = guild ? "Guild estate" : "Your plot";
        var property = services.housing().journalHome(owner, plugin.getTravel().housingWorlds()).orElse(null);
        var slot = property == null ? null : property.slot();
        var location = property == null ? null : property.location();
        List<Row> rows = new ArrayList<>();
        if (!guild && slot != null) rows.add(Row.card("My plots", "Choose a plot to visit or manage", "Open", "home_directory", "eternia:plot/free"));
        if (slot == null || slot.state() == HousingService.State.PACKED) {
            boolean packed = slot != null;
            if (!hexWorld) rows.add(Row.info("Visit a housing world and open this menu again to choose land on the hexagon map."));
            else if (packed && (location == null || !location.isHex())) rows.add(Row.info("Ask staff to help restore this saved plot."));
            else rows.add(Row.card(packed ? "Set down your plot" : "Choose a plot", packed ? "Pick new hexagons on the map" : "Pick your hexagons beside a road", packed ? "Set down" : "Open map", (packed ? "home_restore:" : "home_claim:") + side, "eternia:plot/claim"));
            return new View(name, packed ? "Your plot is packed with everything on it. Choose where to set it down." : guild ? "Your guild has no estate yet." : "You do not have a plot yet. Choose one beside a road to start.",
                rows, noFields(), buttons("","", "", "", "", ""), null);
        }
        var instances = services.provenance().instances(slot.propertyId()).stream().filter(i -> i.state().equals("PLACED")).toList();
        var house = instances.stream().filter(i -> "HOUSE".equals(i.nativeData().get("kind"))).findFirst().orElse(null);
        long placed = instances.stream().filter(i -> "PROP".equals(i.nativeData().get("kind")) && DecorationUnlock.applies(i.contentId())).count();
        int cells = location == null || location.cells() == null ? 0 : location.cells().size();
        String world = location == null ? "an unloaded world" : com.hexvane.eterniamod.runtime.WorldDisplayNames.name(location.worldId());
        String houseName = house == null ? "No house yet" : UiPresentation.contentName(house.contentId());
        // House and production hexagons are counted apart: they are separate allowances.
        String land = cells == 1 ? "1 hexagon" : cells + " hexagons";
        int productionCells = 0;
        if (cells > 0) {
            var production = com.hexvane.eterniamod.production.ProductionRuntime.get();
            String saved = production == null ? "" : production.plot(slot.propertyId()).plot().roles;
            var roles = com.hexvane.eterniamod.production.PlotRoles.resolve(location.cells(), saved, java.util.Set.of(), null);
            productionCells = roles.count(com.hexvane.eterniamod.production.PlotRoles.Role.PRODUCTION);
            int houseCells = cells - productionCells;
            land = houseCells + (houseCells == 1 ? " house hexagon" : " house hexagons") + ", " + productionCells + " production";
        }
        String summary = (cells > 0 ? land + " in " : "In ") + world + " · " + houseName
            + (cells > 0 ? " · " + placed + (placed == 1 ? " decoration placed" : " decorations placed") : "");
        // No house yet: say where houses are placed, the step new players missed in the alpha.
        if (house == null && !guild && hexWorld) rows.add(Row.card("Place your house", "Stand on your plot, then pick a house", "Choose house", "home_view:houses", "eternia:house/log_cabin"));
        if (services.journal().unfinished().stream().anyMatch(op -> op.owner().equals(owner)))
            rows.add(Row.card("Fix my plot", "Something did not finish. Nothing is lost.", "Fix", "home_fix:" + side + ":" + slot.propertyId(), "eternia:guild_voucher/fix"));
        rows.add(Row.card(guild ? "Go to plot" : "Go home", guild ? "Travel to its edge" : "Travel to your default plot", "Go", "home_go:" + side, "eternia:plot/visit"));
        if (cells > 0 && hexWorld) rows.add(Row.card("Add a hexagon", productionCells == 0 ? "Place your free production hexagon"
            : "Choose a hexagon to see its price", "Open map", "home_add:" + side + ":" + slot.propertyId(), "eternia:plot/add"));
        rows.add(Row.card("Move plot", plugin.getFreeMoves().on() ? "Free right now" : "Uses one move credit", "Move", "home_move:" + side, "eternia:move/plot"));
        rows.add(Row.card("Pack plot", plugin.getFreeMoves().on() ? "Free right now" : "Uses one move credit", "Pack", "home_packplot:" + side, "eternia:move/pack"));
        if (house != null) rows.add(Row.card("Pack house", houseName + " and what is inside", "Pack", "home_pack:" + side + ":" + slot.propertyId(), house.contentId()));
        if (guild) rows.add(Row.card("Guild roads", "Plan roads on your estate", "Roads", "home_roads:" + side, "eternia:path/roads"));
        return new View(name, summary, rows, noFields(), buttons("","", "", "", "", ""), null);
    }

    /** House style cards. {@code all} also lists the style standing on the plot (with Pack). */
    private List<Row> houseCards(com.hexvane.eterniamod.EterniaModPlugin plugin, Owner owner, String side, boolean all) {
        var slot = services.housing().journalHome(owner, plugin.getTravel().housingWorlds()).map(HousingService.Property::slot).orElse(null);
        String standing = slot == null ? null : services.provenance().instances(slot.propertyId()).stream()
            .filter(i -> i.state().equals("PLACED") && "HOUSE".equals(i.nativeData().get("kind"))).map(ProvenanceService.Instance::contentId).findFirst().orElse(null);
        var owned = com.hexvane.eterniamod.housing.HouseUnlocks.usable(services, owner, playerRef.getUuid());
        List<Row> rows = new ArrayList<>();
        for (var def : plugin.getBuildingCatalog().asMap().values()) {
            String content = "eternia:house/" + def.getId();
            if (!owned.contains(content) || !com.hexvane.eterniamod.housing.HouseUnlocks.fits(def.getHousingKind(), owner)) continue;
            String name = def.getDisplayName() == null ? UiPresentation.friendlyId(def.getId()) : def.getDisplayName();
            if (content.equals(standing)) { if (all) rows.add(Row.card(name, "On your plot", "Pack", "home_pack:" + side + ":" + slot.propertyId(), content)); continue; }
            rows.add(Row.card(name, standing == null ? "Ready to place" : "Pack your house to switch", standing == null ? "Place" : "", standing == null ? "home_place_house:" + side + ":" + def.getId() : "", content));
        }
        return rows;
    }

    private static List<Row> furnitureFolders() {
        List<Row> rows=new ArrayList<>();
        VanillaFurniture.sets().forEach((set,pieces)->rows.add(Row.card(UiPresentation.friendlyId(set),VanillaFurniture.setCount(set,pieces.size()),"Open set","furniture_set:"+set,pieces.getFirst().block())));
        return rows;
    }

    private View furnitureSet(String set,String side) {
        boolean here=homeHexWorld;
        List<Row> rows=VanillaFurniture.sets().get(set).stream().map(piece->Row.card(piece.displayName(),here?"Unlimited":"Unlimited\nPlace it in a housing world.",here?"Place":"",
            here?"home_place_prop:"+side+":"+piece.id():"",piece.collectionImage())).toList();
        return new View(UiPresentation.friendlyId(set),set.equals("Trees")?"Choose a tree to place on your plot.":"Choose a piece to place on your plot.",rows,noFields(),buttons("All decorations","furniture_set:","","","",""),null);
    }

    private List<Row> propCards(com.hexvane.eterniamod.EterniaModPlugin plugin, Owner owner, String side, boolean modules) {
        var stock = new HashMap<String, CollectionInventory.Entry>();
        var grants = services.ownership().grants(owner);
        var instances = services.provenance().ownedInstances(owner);
        for (var entry : CollectionInventory.summarize(grants, instances, Instant.now()))
            stock.put(entry.contentId(), entry);
        List<Row> rows = new ArrayList<>();
        if(!modules) rows.addAll(furnitureFolders());
        for (var def : plugin.getPropCatalog().asMap().values()) {
            if(VanillaFurniture.includes(def.getId())) continue;
            if (com.hexvane.eterniamod.placement.HexPlacement.isGenerator(def) != modules) continue;
            if (com.hexvane.eterniamod.production.Professions.comingSoonProp(def.getId())) continue;
            String content = "eternia:prop/" + def.getId();
            var entry = stock.get(content);
            if (entry == null) continue;
            long ready = entry.available(), packed = entry.packed(), placed = entry.placed();
            if (!entry.unlimited() && ready == 0 && packed == 0 && placed == 0) continue;
            List<String> parts = new ArrayList<>();
            if (entry.unlimited()) parts.add("Unlimited");
            else if (ready > 0) parts.add(ready + " ready");
            if (packed > 0) parts.add(packed + " packed");
            if (placed > 0) parts.add(placed + " placed");
            String name = def.getDisplayName() == null ? UiPresentation.friendlyId(def.getId()) : def.getDisplayName();
            boolean can = entry.unlimited() || ready > 0 || packed > 0;
            rows.add(Row.card(name, String.join(" · ", parts), can ? "Place" : "", can ? "home_place_prop:" + side + ":" + def.getId() : "", content));
        }
        return rows;
    }

    private static Row terrainBrush() {
        return Row.card("Terrain brush", "Raise or lower the ground from above", "Shape ground", "home_terrain", "Eternia_Ground_Brush");
    }

    private static Row smoothBrush() {
        return Row.card("Smooth terrain", "Soften bumps and fill small dips", "Smooth ground", "home_smooth", "Eternia_Ground_Brush");
    }

    private static Row grassCutter() {
        return Row.card("Cut grass", "Trim grass blades on your plot", "Cut grass", "home_cut_grass", "Eternia_Ground_Brush");
    }

    private List<Row> materialCards(com.hexvane.eterniamod.EterniaModPlugin plugin, Owner owner) {
        var service = com.hexvane.eterniamod.customization.CustomizationBootstrap.service();
        if (service == null) return List.of();
        List<Row> rows = new ArrayList<>();
        var owned = services.ownership().ownedContent(owner);
        rows.add(grassCutter());
        rows.add(terrainBrush());
        rows.add(smoothBrush());
        for (var palette : service.catalog().palettes()) if (owned.contains("eternia:palette/" + palette.id()))
            rows.add(Row.card(palette.name(), "Changes your house's stone and wood", "Preview", "home_palette:" + palette.id(), "eternia:palette/" + palette.id()));
        for (var path : service.catalog().paths()) if (owned.contains("eternia:path/" + path.id()))
            rows.add(Row.card(path.name(), "Paint the ground on your plot", "Paint ground", "home_path:" + path.id(), "eternia:path/" + path.id()));
        var slot = services.housing().journalHome(owner, plugin.getTravel().housingWorlds()).map(HousingService.Property::slot).orElse(null);
        if (slot != null && services.provenance().instances(slot.propertyId()).stream().anyMatch(i -> i.state().equals("PLACED") && "PATH".equals(i.nativeData().get("kind"))))
            rows.add(Row.card("Remove path", "Puts the ground back", "Remove", "home_path_remove", "eternia:path/remove"));
        return rows;
    }

    /** Runs a Home button. World thread. */
    private void homeAction(Ref<EntityStore> ref, Store<EntityStore> store, String route) {
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        String[] parts = route.split(":");
        String action = parts[0];
        if (action.equals("home_wild")) {
            if (!com.hexvane.eterniamod.wildland.WildMapPage.open(plugin, ref, store, playerRef, parts.length > 1 && parts[1].equals("g")))
                homeStatus("Land can only be claimed in adventure worlds.");
            return;
        }
        if (action.equals("home_palette")) {
            com.hexvane.eterniamod.customization.CustomizationMenus.palette(plugin, ref, store, playerRef, parts[1]);
            return;
        }
        if (action.equals("home_path")) {
            com.hexvane.eterniamod.customization.CustomizationMenus.path(plugin, ref, store, playerRef, parts[1]);
            return;
        }
        if (action.equals("home_smooth")) {
            com.hexvane.eterniamod.customization.CustomizationMenus.smooth(plugin,ref,store,playerRef);
            return;
        }
        if (action.equals("home_cut_grass")) {
            com.hexvane.eterniamod.customization.CustomizationMenus.cutGrass(plugin,ref,store,playerRef);
            return;
        }
        if (action.equals("home_terrain")) {
            com.hexvane.eterniamod.customization.CustomizationMenus.terrain(plugin,ref,store,playerRef);
            return;
        }
        if (action.equals("home_directory")) {
            com.hexvane.eterniamod.housing.MyPlotsPage.open(plugin, ref, store, playerRef);
            return;
        }
        if (route.equals("home_go:p")) {
            close();
            plugin.getTravel().goToOwnPlot(playerRef);
            return;
        }
        if (action.equals("home_packplot") || action.equals("home_move")) {
            com.hexvane.eterniamod.housing.MyPlotsPage.chooseForMove(plugin, ref, store, playerRef,
                parts[1].equals("g"), action.equals("home_move"));
            return;
        }
        if (action.equals("home_place_prop")) {
            Owner inventory = Owner.player(actor);
            if (parts[1].equals("g")) {
                var member = services.guilds().membershipsNow(List.of(actor)).get(actor);
                if (member == null) { homeStatus("Join a guild to use its inventory."); return; }
                inventory = Owner.guild(member.guildId());
            }
            com.hexvane.eterniamod.housing.HousingInventory.placeProp(plugin, ref, store, playerRef, inventory, parts[2]);
            return;
        }
        Owner owner = Owner.player(actor);
        if (parts.length > 1 && parts[1].equals("g")) {
            var member = services.guilds().membershipsNow(List.of(actor)).get(actor);
            if (member == null) { homeStatus("Join a guild to manage its estate."); return; }
            owner = Owner.guild(member.guildId());
        }
        var property = services.housing().journalHome(owner, plugin.getTravel().housingWorlds()).orElse(null);
        var slot = property == null ? null : property.slot();
        var location = property == null ? null : property.location();
        var pages = store.getComponent(ref, com.hypixel.hytale.server.core.entity.entities.Player.getComponentType()).getPageManager();
        if ((action.equals("home_add") || action.equals("home_pack") || action.equals("home_fix"))
            && (slot == null || parts.length != 3 || !slot.propertyId().toString().equals(parts[2]))) {
            homeStatus("Your home plot changed. Reopen Home and choose the plot again."); return;
        }
        String inWorld = location == null ? "" : "Go to " + com.hexvane.eterniamod.runtime.WorldDisplayNames.name(location.worldId()) + " first.";
        boolean here = location != null && store.getExternalData().getWorld().getName().equals(location.worldId());
        switch (action) {
            case "home_restore" -> {
                if (slot != null && slot.state() == HousingService.State.PACKED && location != null && location.isHex())
                    com.hexvane.eterniamod.claimmap.ClaimMapRoutes.restore(plugin, ref, store, playerRef, owner.kind() == Owner.Kind.GUILD, slot.operationId());
                else homeStatus("Reopen Home to see your current plot.");
            }
            case "home_claim" -> com.hexvane.eterniamod.claimmap.ClaimMapRoutes.claimNew(plugin, ref, store, playerRef, owner.kind() == Owner.Kind.GUILD);
            case "home_go" -> { close(); plugin.getTravel().visitPlot(playerRef, owner); }
            case "home_add" -> { if (slot == null || !here || !com.hexvane.eterniamod.claimmap.ClaimMapRoutes.expand(plugin, ref, store, playerRef, slot.propertyId())) homeStatus(inWorld); }
            case "home_pack" -> { if (slot != null) pages.openCustomPage(ref, store, new com.hexvane.eterniamod.ui.BuildingPickupPage(playerRef, slot.propertyId()).withReturnFrom(pages.getCustomPage())); }
            case "home_fix" -> com.hexvane.eterniamod.housing.PropRecoveryMenu.open(plugin, ref, store, playerRef, slot.propertyId());
            case "home_roads" -> com.hexvane.eterniamod.guildroads.GuildRoads.open(ref, store, playerRef);
            case "home_place_house" -> com.hexvane.eterniamod.housing.HousingInventory.placeHouse(plugin, ref, store, playerRef, owner, parts[2]);
            case "home_path_remove" -> com.hexvane.eterniamod.customization.CustomizationMenus.removePath(plugin, ref, store, playerRef);
            default -> { }
        }
    }

    private void homeStatus(String text) { status = text; generation++; rebuild(); }


    /** A route may lead only to this desk's own sections and trades; everything else belongs to another NPC or the Journal. */
    private boolean allowed(String route){
        if(route.startsWith("nav:")){try{return desk.sections.contains(Section.valueOf(route.substring(4)));}catch(IllegalArgumentException unknown){return false;}}
        if(route.startsWith("external:")){try{return desk.actions.contains(SocialUiActions.Action.valueOf(route.substring(9)));}catch(IllegalArgumentException unknown){return false;}}
        if(route.startsWith("shop_visit:"))return desk==Desk.BROKER;
        if(route.equals("news_website") || route.equals("news_discord")) return desk == Desk.CRIER;
        if(route.equals("intro_toolkit"))return desk==Desk.GUIDE;
        if(route.equals("records") || route.equals("beta_notice"))return desk==Desk.JOURNAL;
        return true;
    }

    private void buildDeskHome(UICommandBuilder commands, UIEventBuilder events, Ref<EntityStore> ref, Store<EntityStore> store) {
        commands.set("#SideBar.Visible", false);
        if (desk == Desk.GATEHOUSE && view.gate != null) {
            commands.append("#ServicesBody", com.hexvane.eterniamod.gatehouse.GatehouseDesk.DOCUMENT);
            com.hexvane.eterniamod.gatehouse.GatehouseDesk.render(commands, view.gate, (selector, route) -> bind(events, selector, route), busy, status);
            if (!view.document.isEmpty()) commands.set("#GateGreeting.TextSpans", greeting());
            if (initialLoad) { initialLoad = false; store.getExternalData().getWorld().execute(()->{if(!isDismissed()&&ref.isValid())refresh(ref, store, "");}); }
            return;
        }
        commands.append("#ServicesBody", "EterniaMod/ServicesDesk.ui");
        commands.set("#DeskGreeting.TextSpans", greeting());
        commands.set("#DeskStatus.TextSpans", Message.raw(busy ? "Working…" : status));
        for (int i = 0; i < view.tiles.size(); i++) {
            Tile tile = view.tiles.get(i);
            boolean usable = !tile.route.isEmpty() && allowed(tile.route);
            String selector = JournalChrome.tile(commands, i, tile.title, tile.detail, tile.icon, tile.primary, busy || !usable);
            if (usable) bind(events, selector, tile.route);
        }
        if (initialLoad) { initialLoad = false; store.getExternalData().getWorld().execute(()->{if(!isDismissed()&&ref.isValid())refresh(ref, store, "");}); }
    }

    /** The desk's greeting: prowl's line for this NPC when there is one, with the player's name filled in. */
    private Message greeting() {
        return view.document.isEmpty() ? Message.raw(view.description) : Message.translation(view.document).param("player", playerRef.getUsername());
    }

    /** The Journal's top tabs in order, for pages outside the Journal frame (Records) that show the same bar. */
    public static List<Section> journalSections(){return Desk.JOURNAL.sections;}
    public static String journalTabLabel(Section entry){return switch(entry){case HOUSING->"Home";case MAIL->"Mail";case SEASON->"Seasons";default->entry.title;};}
    public static String journalTabIcon(Section entry){return sectionIcon(entry);}
    private String tabLabel(Section entry){return switch(entry){case HOUSING->"Home";case MAIL->"Mail";case SEASON->"Seasons";default->entry.title;};}
    private String sectionName(Section entry){return desk==Desk.JOURNAL?tabLabel(entry):entry.title;}
    private static String sectionIcon(Section entry){return switch(entry){case GREETER,WORLDS->"worlds";case HOUSING->"housing";case GUILD->"guild";case FRIENDS->"members";case PARTY->"party";case MAIL->"mail";case SHOP->"market";case QUESTS->"quests";case SEASON->"season";case COLLECTION->"collection";case STORE->"crown";case COMING_SOON->"games";case RULES->"charter";case NEWS->"board";};}
    private String sectionNote(Section entry){return switch(entry){
        case GREETER->"How life in Eternia works.";
        case HOUSING->desk==Desk.JOURNAL?"Your plot and home at a glance.":"Your plot, moves and building rules.";
        case GUILD->"Your guild, its members and roles.";
        case FRIENDS->"Your friends, who is online and where.";
        case PARTY->"Your party and who is with you.";
        case MAIL->"Letters and parcels from other players.";
        case SHOP->"Real listings from players across Eternia.";
        case QUESTS->"Goals that earn season points and coins.";
        case SEASON->"Every pass stays yours forever.";
        case COLLECTION->"Everything you have earned, bought or unlocked.";
        case STORE->"Styles, decorations, titles and pets.";
        case WORLDS->"The worlds beyond the Hub.";
        case COMING_SOON->"Something fun is on the way.";
        case NEWS->"News from the Eternia community.";
        case RULES->"How we keep Eternia fun for everyone.";
    };}
    private static void bar(UICommandBuilder commands,String fill,String rest,long value,long total){int amount=total<=0?0:(int)Math.max(0,Math.min(1000,(double)value/total*1000));commands.set(fill+".Visible",amount>0);commands.set(rest+".Visible",amount<1000);commands.set(fill+".FlexWeight",Math.max(1,amount));commands.set(rest+".FlexWeight",Math.max(1,1000-amount));}

    private void bind(UIEventBuilder events, String selector, String route) {
        String token = generation + ":" + allowedActions.size();
        allowedActions.put(token, route);
        EventData data = new EventData().append("Action", token);
        if (route.equals("collection_search")) data.append("@Search","#SearchText.Value");
        // The desk home has no text fields; asking the client for their values disconnects the player.
        if (!deskHome) data.append("@One", "#FieldOne.Value").append("@Two", "#FieldTwo.Value").append("@Three", "#FieldThree.Value");
        boolean tick = selector.endsWith(" #QuestPin") || selector.equals("#ShowQuests");
        if (tick) data.append("@Ticked", selector + ".Value");
        events.addEventBinding(tick ? CustomUIEventBindingType.ValueChanged : CustomUIEventBindingType.Activating, selector, data, false);
    }

    @Override public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Data data) {
        if (isDismissed() || registration.closed) return;
        if (pending == null && !busy) {
            if (data.one != null) one = bounded(data.one, 2000);
            if (data.two != null) two = bounded(data.two, 2000);
            if (data.three != null) three = bounded(data.three, 2000);
        }
        String route = allowedActions.get(data.action);
        if (route == null) return;
        if (route.equals("close")) { close(); return; }
        if (busy) return;
        // The page itself just drew this tick, for example after "Pin all"; only a press by the player changes it.
        if (data.ticked != null && data.ticked == TICKED_ROUTES.stream().anyMatch(route::startsWith)) return;
        if(!allowed(route))return;
        if (route.equals("news_website") || route.equals("news_discord")) {
            boolean discord = route.equals("news_discord");
            String url = discord ? com.hexvane.eterniamod.EterniaModPlugin.get().getRuntimeConfig().discordUrl()
                : "https://eternia-hytale.com";
            playerRef.sendMessage(Message.raw(discord ? "Eternia Discord: " : "Eternia website: ").insert(Message.raw(url).link(url)));
            close();
            return;
        }
        if (route.equals("collection_search") || route.equals("collection_search_clear")) {
            collectionSearch = route.equals("collection_search_clear") || data.search == null ? "" : bounded(data.search,80).strip();
            previewContent = ""; page = 0;
            generation++; rebuild(); return;
        }
        if(route.equals("desk_home")&&desk.identity!=null){deskHome=true;section=desk.sections.getFirst();mode="";focus="";page=0;one=two=three="";draftCapabilities=null;pending=null;refresh(ref,store,"");return;}
        if(route.equals("return_parent")){store.getExternalData().getWorld().execute(()->{if(ref.isValid()&&!isDismissed())returnOrClose(ref,store);});return;}
        if(route.equals("beta_notice")){store.getExternalData().getWorld().execute(()->{if(ref.isValid()&&!isDismissed())BetaNoticePage.openFromJournal(ref,store,playerRef);});return;}
        if(route.equals("records")){SocialUiBootstrap.rememberTab(playerRef,"RECORDS");store.getExternalData().getWorld().execute(()->{if(ref.isValid()&&!isDismissed())com.hexvane.eterniamod.stats.StatsPage.open(ref,store,playerRef,playerRef.getUuid(),playerRef.getUsername());});return;}
        if (route.startsWith("nav:")) {
            if(isJournal()) SocialUiBootstrap.rememberTab(playerRef,route.substring(4));
            if(route.equals("nav:WORLDS")){registration.actions.perform(SocialUiActions.Action.WORLD_SELECT,ref,store,playerRef);return;}
            if(route.equals("nav:GUILD")){registration.openGuild(ref,store,playerRef);return;}
            if(route.equals("nav:FRIENDS")){registration.openFriends(ref,store,playerRef,false);return;}
            if(route.equals("nav:PARTY")){registration.openParty(ref,store,playerRef);return;}
            if(route.equals("nav:STORE")){var opened=registration.actions.perform(SocialUiActions.Action.STORE_OPEN,ref,store,playerRef);if(!opened.opened()){status=opened.message();generation++;rebuild();}return;}
            // Home goes straight to the housing menu; the old summary screen was an extra click.
            // An unfinished placement or claim draft is picked up again before Home opens.
            if(route.equals("nav:HOUSING")&&desk==Desk.JOURNAL&&com.hexvane.eterniamod.housing.HousingInventory.prepare(com.hexvane.eterniamod.EterniaModPlugin.get(),ref,store,playerRef))return;
            section = Section.valueOf(route.substring(4)); deskHome = false; previewContent = ""; mode = ""; focus = ""; page = 0; one = two = three = ""; draftCapabilities = null; pending = null;
            refresh(ref, store, ""); return;
        }
        if (route.equals("next") || route.equals("previous")) { page = Math.max(0, page + (route.equals("next") ? 1 : -1)); generation++; rebuild(); return; }
        if (route.equals("cancel_confirmation")) { pending = null; generation++; rebuild(); return; }
        if (route.equals("confirm")) { Pending current = pending; if (current == null) return; pending = null;
            if (current.route.startsWith("cmd_run:")) { commandRoute(current.route, true); return; }
            if (current.route.startsWith("home_")) { generation++; rebuild(); homeAction(ref, store, current.route); return; } runDomain(ref, store, current.route, current.input); return; }
        if(route.startsWith("mount_summon:")){
            close();com.hexvane.eterniamod.collections.MountRuntime.summon(services,playerRef,ref,store,route.substring(13));return;
        }
        if (route.startsWith("external:")) {
            SocialUiActions.Result result = registration.actions.perform(SocialUiActions.Action.valueOf(route.substring(9)), ref, store, playerRef);
            if (!result.opened()) { status = result.message(); generation++; rebuild(); }
            return;
        }
        if (route.startsWith("shop_visit:")) {
            var result = registration.actions.visitShop(route.substring(11), ref, store, playerRef);
            if (!result.opened()) { status = result.message(); generation++; rebuild(); }
            return;
        }
        if(route.equals("intro_toolkit")){status=com.hexvane.eterniamod.customization.CustomizationTools.reissue(ref,store,playerRef,true);generation++;rebuild();return;}
        if (route.equals("refresh")) { refresh(ref, store, ""); return; }
        if (route.equals("mail_send")) {
            var result=registration.actions.composeMail(one,two,three,ref,store,playerRef);
            if(!result.opened()){status=result.message();generation++;rebuild();}return;
        }
        if (route.equals("back") && section == Section.GUILD) { registration.openGuild(ref, store, playerRef); return; }
        if (route.equals("back")) { mode = ""; focus = ""; one = two = three = ""; page = 0; draftCapabilities = null; refresh(ref, store, ""); return; }
        if (route.equals("mail_compose")) { mode="compose";focus="";page=0;refresh(ref,store,"");return; }
        if(route.startsWith("guild_assign_select:")){two=route.substring(20);pending=new Pending("guild_assign",input(),"Assign the selected role to "+view.title+"? Your current guild permissions are checked when you confirm.");generation++;rebuild();return;}
        if (route.equals("guild_roles")) { mode = "roles"; page = 0; refresh(ref, store, ""); return; }
        if (route.equals("guild_board")) { registration.openBoard(ref,store,playerRef);return; }
        if (route.startsWith("guildpage:")) { registration.openGuildAt(ref,store,playerRef,route.substring(10));return; }
        if (route.startsWith("member_select:")) { one = route.substring(14);mode="member";focus=one;page=0;refresh(ref,store,"");return; }
        if (route.startsWith("role_select:")) { mode = "role_edit"; focus = route.substring(12); draftCapabilities = null; page = 0; refresh(ref, store, ""); return; }
        if (route.equals("new_role")) { mode = "role_edit"; focus = ""; one = "role_"+UUID.randomUUID().toString().replace("-",""); two = "Custom role"; three = "50"; draftCapabilities = new HashSet<>(); page = 0; refresh(ref, store, ""); return; }
        if (route.startsWith("cap:")) { String capability = route.substring(4); if (draftCapabilities == null || !EDITABLE_CAPABILITIES.contains(capability)) return;
            if (!draftCapabilities.add(capability)) draftCapabilities.remove(capability); refresh(ref, store, "Draft updated; save to apply permissions."); return; }
        if (route.startsWith("mail_read:")) { mode = "message"; focus = route.substring(10); page = 0; runDomain(ref, store, "mail_mark", input()); return; }
        if (route.startsWith("gate_view:")) { section = Section.SEASON; deskHome = false; mode = "rewards"; focus = route.substring(10); page = 0; refresh(ref, store, ""); return; }
        if (route.equals("gate_quests") && view.gate != null && view.gate.bounties() != null) { section = Section.SEASON; deskHome = false; mode = "quests"; focus = view.gate.bounties().passId(); page = 0; refresh(ref, store, ""); return; }
        if (route.startsWith("season_view:")) { mode = "rewards"; focus = route.substring(12); page = 0; refresh(ref, store, ""); return; }
        if (route.equals("season_quests")) { mode = "quests"; page = 0; refresh(ref, store, ""); return; }
        if (route.equals("season_xp")) { mode = "xp"; page = 0; refresh(ref, store, ""); return; }
        if (route.equals("season_rewards")) { mode = "rewards"; page = 0; refresh(ref, store, ""); return; }
        if (route.equals("home_production")) { SocialUiBootstrap.rememberTab(playerRef,"PRODUCTION"); if (!com.hexvane.eterniamod.production.ProductionJournalPage.open(ref, store, playerRef)) homeStatus("Production is not running right now."); return; }
        if (section == Section.COLLECTION && mode.equals("materials") && route.startsWith("material_filter:")) {
            String selected = route.substring("material_filter:".length());
            if (!Set.of("paint", "palettes", "tools").contains(selected)) return;
            focus = selected.equals(focus) ? "" : selected;
            page = 0;
            refresh(ref, store, "");
            return;
        }
        if (route.startsWith("furniture_set:")) { focus=route.substring("furniture_set:".length()); page=0; refresh(ref,store,""); return; }
        if (route.startsWith("home_view:")) { mode = route.substring(10).equals("home") ? "" : route.substring(10); focus = ""; page = 0; refresh(ref, store, ""); return; }
        if (route.startsWith("home_")) { homeAction(ref, store, route); return; }
        if (route.startsWith("cmd_") || route.equals("collection_view:commands")) { commandRoute(route); return; }
        if (route.startsWith("collection_view:")) { mode = route.substring(16); focus = ""; previewContent = ""; petFilter = "all"; petSelected = ""; page = 0; refresh(ref, store, ""); return; }
        if (route.startsWith("rank_view:")) { mode = "ranks"; focus = RankMenu.open(route.substring(10)); previewContent = ""; page = 0; refresh(ref, store, ""); return; }
        if (route.startsWith(RankMenu.LOOK)) {
            var look = RankMenu.parse(route);
            previewModel = look.kind() == null ? null : com.hexvane.eterniamod.ui.ContentModel.of(look.kind(), List.of(look.assetId()));
            previewContent = look.contentId();
            generation++; rebuild(); return;
        }
        if (route.equals("rank_store")) {
            String url = websiteStore();
            if (url.isEmpty()) return;
            close();
            playerRef.sendMessage(Message.raw("See rank prices: ").insert(Message.raw(url).link(url)));
            return;
        }
        if (route.startsWith("collection_preview:")) { previewContent = route.substring(19); previewModel = null; generation++; rebuild(); return; }
        if (route.equals("collection_preview_close")) { previewContent = ""; generation++; rebuild(); return; }
        if (route.startsWith("collection_place:")) {
            String content = route.substring(17), id = content.substring(content.indexOf('/') + 1);
            Owner owner = Owner.player(playerRef.getUuid());
            var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
            if (content.startsWith("eternia:house/")) com.hexvane.eterniamod.housing.HousingInventory.placeHouse(plugin, ref, store, playerRef, owner, id);
            else com.hexvane.eterniamod.housing.HousingInventory.placeProp(plugin, ref, store, playerRef, owner, id);
            return;
        }
        if (route.startsWith("pet_select:")) { petSelected = route.substring(11); generation++; rebuild(); return; }
        if (route.startsWith("pet_filter:")) { petFilter = route.substring(11); petSelected = ""; generation++; rebuild(); return; }
        if (route.startsWith("pet_view:")) { mode = "pet"; focus = route.substring(9); page = 0; refresh(ref, store, ""); return; }
        if (Set.of("guild_leave", "guild_assign", "guild_remove", "guild_transfer", "role_save", "mail_archive").contains(route)) {
            String explanation = switch (route) {
                case "guild_leave" -> "Leave this guild? Guild conveniences end immediately. An attached personal plot is returned after the 48-hour grace period.";
                case "guild_assign" -> "Assign role “" + two + "” to “" + (mode.equals("member")?view.title:one) + "”? The service rechecks your current permission before saving.";
                case "guild_remove" -> "Remove “"+view.title+"” from the guild? Their guild conveniences end immediately. An attached personal plot is returned after the 48-hour grace period. Your current role and their rank are checked again.";
                case "guild_transfer" -> "Make “"+view.title+"” the guild leader? They receive all leader powers and you become an officer. Your current leadership and their membership are checked again.";
                case "role_save" -> "Save role “" + two + "” with " + (draftCapabilities == null ? 0 : draftCapabilities.size()) + " allowed capabilities?";
                default -> "Archive this message? Its attachments must already be claimed.";
            };
            pending = new Pending(route, input(), explanation); generation++; rebuild(); return;
        }
        runDomain(ref, store, route, input());
    }

    private Input input() { return new Input(one, two, three, mode, focus, draftCapabilities == null ? Set.of() : Set.copyOf(draftCapabilities)); }
    private Request request(Input input, Store<EntityStore> store) {
        var world = store.getExternalData().getWorld();
        boolean place = section == Section.HOUSING || section == Section.COLLECTION;
        boolean hex = place && com.hexvane.eterniamod.claimmap.ClaimMapRoutes.inHexWorld(store);
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        boolean adventure = section == Section.HOUSING && plugin != null && com.hexvane.eterniamod.wildland.WildProtection.covered(plugin, world);
        homeHexWorld = hex; homeAdventure = adventure;
        return new Request(section, input, desk, deskHome, hex, adventure, world.getName());
    }

    private void refresh(Ref<EntityStore> ref, Store<EntityStore> store, String notice) {
        // The Commands category is built from the game's command list in memory; it never reads storage.
        if (commandsMode()) { if (!busy) showCommands(notice); return; }
        Request request = request(input(), store);
        // The same list stays up while it reloads, so its scroll bar keeps its place.
        if (!samePart()) view = View.empty(section.title, "Loading your latest information…");
        work(ref, store, () -> loaded(request, notice), false);
    }

    private Loaded loaded(Request request, String notice) {
        if (request.section != Section.QUESTS) return new Loaded(loadSnapshot(request), notice, true);
        return services.batch(() -> new Loaded(loadSnapshot(request), notice, !services.tutorial().state(actor).trackerHidden()));
    }

    private void runDomain(Ref<EntityStore> ref, Store<EntityStore> store, String route, Input input) {
        Request request = request(input, store);
        String receipt = "native:" + pageReceipt + ":" + operationNumber;
        work(ref, store, () -> {
            String notice = mutate(route, input, receipt);
            if(section==Section.COLLECTION)CollectionBootstrap.refresh();
            return loaded(request, notice);
        }, true);
    }

    private void work(Ref<EntityStore> ref, Store<EntityStore> store, Supplier<Loaded> operation, boolean mutation) {
        if (busy || registration.closed) return;
        busy = true; long expected = ++generation;
        // Show the new section immediately instead of leaving the previous page on screen.
        rebuild();
        var world = store.getExternalData().getWorld();
        CompletableFuture.supplyAsync(operation, registration.executor).whenComplete((loaded, failure) -> world.execute(() -> {
            if (isDismissed() || registration.closed || !ref.isValid() || expected != generation) return;
            busy = false;
            if (failure == null) {
                if (mutation) operationNumber++;
                // Role drafts own their field values across the temporary loading view.
                if (!(section == Section.GUILD && mode.equals("role_edit"))
                    && !Arrays.equals(view.fields, loaded.view.fields)) one = two = three = "";
                view = loaded.view;
                if (view.seasonNav != null) { seasonNav = view.seasonNav; focus = seasonNav.pass(); if (focus.isEmpty()) mode = ""; }
                status = loaded.notice;
                trackerVisible = loaded.trackerVisible;
                if (view.role != null && draftCapabilities == null) {
                    GuildService.Role role = view.role;
                    boolean builtIn = Set.of("leader", "officer", "architect", "quartermaster", "member").contains(role.id());
                    one = builtIn ? "role_"+UUID.randomUUID().toString().replace("-","") : role.id(); two = builtIn ? role.name() + " custom" : role.name(); three = Integer.toString(Math.max(1, role.rank()));
                    draftCapabilities = new HashSet<>(role.capabilities()); draftCapabilities.retainAll(EDITABLE_CAPABILITIES);
                }
            } else {
                Throwable cause = failure; while (cause.getCause() != null) cause = cause.getCause();
                status = cause instanceof DomainException || cause instanceof IllegalArgumentException ? cause.getMessage() : "This operation could not be completed. Try again or contact a steward.";
                if (view.title.equals("Loading")) view = View.empty(section.title, "Account information is currently unavailable. Reopen this section to retry.");
            }
            page = Math.min(page, Math.max(0, (view.rows.size() - 1) / visiblePageSize()));
            generation++; rebuild();
        }));
    }

    private String mutate(String route, Input input, String receipt) {
        if (route.equals("quest_pin_all")) {
            services.batch(() -> {
                services.seasons().pinAllQuests(actor);
                return services.tutorial().pinAllTowns(actor);
            });
            com.hexvane.eterniamod.tutorial.TutorialRuntime.invalidate(actor);
            return "All available quests pinned.";
        }
        if (route.startsWith("town_track:") || route.startsWith("town_untrack:")) {
            boolean track = route.startsWith("town_track:");
            services.tutorial().trackTown(actor, route.substring(route.indexOf(':') + 1), track);
            com.hexvane.eterniamod.tutorial.TutorialRuntime.invalidate(actor);
            return track ? "Town visit tracked." : "Town visit hidden from your tracker.";
        }
        if (route.equals("quest_hud_hide") || route.equals("quest_hud_show")) {
            boolean hidden = route.equals("quest_hud_hide");
            services.tutorial().setTrackerHidden(actor, hidden);
            com.hexvane.eterniamod.tutorial.TutorialRuntime.invalidate(actor);
            return hidden ? "Quest tracker hidden. Your selections are saved." : "Quest tracker shown.";
        }
        if (route.startsWith("quest_pin:") || route.startsWith("quest_unpin:")) {
            boolean pin = route.startsWith("quest_pin:");
            services.seasons().pinQuest(actor, route.substring(route.indexOf(':') + 1), pin);
            return pin ? "Quest pinned. Open Quests in your Journal to unpin it." : "Quest unpinned.";
        }
        switch (route) {
            case "guild_create" -> { services.guilds().create(actor, input.one.trim(), receipt); return "Guild created. Open Guild again to manage members and permissions."; }
            case "guild_invite" -> { GuildNotices.invite(services, actor, account(input.one)); return "Invitation sent. They can open Guild in their Journal and press Accept invite."; }
            case "guild_accept" -> { services.guilds().acceptInvite(actor, input.two.trim()); GuildNotices.confirmJoin(services, actor); return "Guild invitation accepted. Open Guild to see your membership."; }
            case "guild_assign" -> { services.guilds().assignRole(actor, input.mode.equals("member")?UUID.fromString(input.focus):account(input.one), input.two.trim()); return "Member role updated."; }
            case "guild_remove" -> { services.guilds().remove(actor,UUID.fromString(input.focus));return "Member removed. Any attached-plot return deadline is now recorded."; }
            case "guild_transfer" -> { services.guilds().transferLeadership(actor,UUID.fromString(input.focus));return "Leadership transferred. Your role is now officer."; }
            case "guild_leave" -> { services.guilds().leave(actor); return "You left the guild. Any attached-plot return deadline is recorded on your account."; }
            case "role_save" -> { services.guilds().defineRole(actor, new GuildService.Role(input.one.trim(), input.two.trim(), Integer.parseInt(input.three.trim()), input.capabilities)); return "Guild role saved. Assign it from the member screen."; }
            case "mail_mark" -> { services.mail().markRead(actor, input.focus); return "Message opened."; }
            case "mail_claim" -> { services.mail().claim(actor, input.focus); return "Attachments are ready to collect in Deliveries."; }
            case "mail_claim_all" -> { services.mail().claimAll(actor); return "Unclaimed attachments moved to your delivery inbox."; }
            case "mail_archive" -> { services.mail().archive(actor, input.focus); return "Message archived. Return to Mailbox to continue."; }
            case "season_activate" -> { services.seasons().select(actor, input.focus); return "Active season changed. Every season keeps its existing progress."; }
            case "pet_follow" -> { services.collection().follow(actor, UUID.fromString(input.focus)); return "Your pet will join you shortly."; }
            case "pet_home" -> { var property = services.housing().home(Owner.player(actor)).orElseThrow(() -> new IllegalArgumentException("Claim an active home first.")); services.collection().assignProperty(actor, UUID.fromString(input.focus), property.propertyId()); return "Your pet is settling in at home."; }
            case "pet_unassign" -> { services.collection().unassign(actor, UUID.fromString(input.focus)); return "Pet assignment cleared."; }
            default -> {
                if (route.startsWith("collection_equip:")) {
                    services.collection().equip(actor, route.substring(17));
                    return "Your new look will appear shortly.";
                }
                if (route.startsWith("collection_clear:")) {
                    String[] parts = route.substring(17).split(":", 2);
                    services.collection().unequip(actor, CollectionService.Kind.valueOf(parts[0]), parts.length > 1 ? parts[1] : "");
                    return "Selection cleared.";
                }
                if (route.startsWith("petmenu_")) return PetMenu.act(services, actor, route);
                if (route.startsWith("pet_adopt:")) {
                    String[] parts = route.substring(10).split(":", 2);
                    services.collection().materializePet(Owner.player(actor), parts[0], Long.parseLong(parts[1]));
                    return "Pet added to your collection. Open Pets to choose its assignment.";
                }
                if (route.startsWith("gate_activate:")) return com.hexvane.eterniamod.gatehouse.GatehouseActions.activate(services.seasons(), actor, route.substring(14));
                if (route.startsWith("gate_claim:")) return com.hexvane.eterniamod.gatehouse.GatehouseActions.claimAll(services.seasons(), actor, route.substring(11));
                if (route.startsWith("reward:")) {
                    String[] reward = route.substring(7).split(":");
                    services.seasons().claimReward(actor, input.focus, SeasonService.Track.valueOf(reward[0]), Integer.parseInt(reward[1]), Integer.parseInt(reward[2]));
                    return "Reward claimed. It is yours to keep.";
                }
                throw new IllegalArgumentException("This action is no longer available. Refresh this section.");
            }
        }
    }

    private UUID account(String value) {
        try { UUID id = UUID.fromString(value.trim()); if (services.accounts().find(id).isPresent()) return id; } catch (IllegalArgumentException ignored) {}
        return services.accounts().findByName(value.trim()).orElseThrow(() -> new IllegalArgumentException("No known player has that name. They must join Eternia first.")).id();
    }

    private String name(UUID id) { return MailService.POSTMASTER.equals(id) ? "Eternia" : services.accounts().find(id).map(AccountService.Account::displayName).orElse("Unknown player"); }

    private record ViewKey(UUID actor,Request request) {}
    private View loadSnapshot(Request request){
        return switch(request.section){
            case COLLECTION,SHOP -> services.readView(new ViewKey(actor,request),java.time.Duration.ofSeconds(2),()->load(request));
            case GREETER,STORE,WORLDS,COMING_SOON,RULES,NEWS -> load(request);
            default -> services.batch(()->load(request));
        };
    }
    private View load(Request request) {
        Input input = request.input;
        if (request.home) return deskView(request.desk);
        return switch (request.section) {
            case GREETER -> new View("Welcome to Eternia", "I'm Prowl. Build a home, find your people, and explore at your own pace.", List.of(
                Row.info("Your first plot, house hexagon and one plot move are free."),
                Row.info("You can choose from several free houses and props. Open your Journal to browse your Collection."),
                Row.info("Take the World Portal to the housing world and type /e claim. Pick a green house hexagon near another player's house or beside a road. Choose Claim this plot, then Yes, claim it."),
                Row.info("Type /home to reach your plot. Stand inside your house hexagon and open your Journal. Choose Home, then Houses. Choose Place on a starter house to see its preview."),
                Row.info("Use the arrows to position your house and rotate it to face the road. Choose Place when you are happy with the preview. If you choose Walk around, press your Journal key (default J) or type /e housing to reopen the placement controls."),
                Row.info("For your free production hexagon, open Home and choose Add a hexagon. Pick a green hexagon beside your plot. Choose Add production hexagon, then Yes, add it."),
                Row.info("Stand on your production hexagon. Open Home, choose Production stations, then choose Place on the Crop Plot to pick it up. Aim at the ground so the whole preview fits inside the hexagon. Use the control marked Place it to set it down."),
                Row.info("Your personal plot is yours. Talk to Torren Ironbough about claiming a separate estate for your guild."),
                Row.info("Select a Season Pass and earn progress through normal play. Old seasons never expire."),
                Row.info("Press J any time to open your Journal: guild, quests, seasons and your collection. Read mail at the mailbox on your plot.")),
                noFields(), buttons("Starter toolkit", "intro_toolkit", "", "", "", ""), null);
            case HOUSING -> {
                if (request.desk == Desk.JOURNAL) yield homeView(input, request.hexWorld, request.adventure);
                var housing = services.housing().home(Owner.player(actor)).orElse(null);
                List<Row> rows = new ArrayList<>();
                rows.add(Row.info(housing == null ? "Claim your free house hexagon beside a road in the housing world with /e claim." : "Your home · " + UiPresentation.friendlyId(housing.state().name())));
                services.housing().homeLocation(Owner.player(actor)).ifPresent(location -> {
                    int cells = location.cells() == null ? 0 : location.cells().size();
                    String size = cells == 0 ? location.width() + " × " + location.depth() : cells + (cells == 1 ? " hexagon" : " hexagons");
                    rows.add(Row.info(size + " in " + com.hexvane.eterniamod.runtime.WorldDisplayNames.name(location.worldId()) + (location.guildId()==null?"":" · Guild neighbourhood")));
                });
                rows.add(Row.info("Move credits available: " + services.ownership().available(Owner.player(actor), HousingService.MOVE_CREDIT)));
                rows.add(Row.info("Press J any time to reopen your Journal. Choose Home, then Houses to place your starter house."));
                rows.add(Row.info("For your first station, open Home and choose Add a hexagon. Pick a green hexagon beside your plot, choose Add production hexagon, then Yes, add it. Your first production hexagon is free."));
                rows.add(Row.info("Choose a Crop Plot for crops or a Mine Shaft for ore."));
                rows.add(Row.info("Stand on your production hexagon. Open Home, then Production stations. Choose Place on your station, aim inside the hexagon, and use Place it to set it down."));
                rows.add(Row.info("Your stations work while you are online in any world. Collect a full cart for its biggest bonus. If you leave it longer, the extra loads still sell for their regular value."));
                rows.add(Row.info("Work a station by hand to earn extra goods. Each use adds 1% to its output until midnight UTC, up to "
                    + com.hexvane.eterniamod.production.ProductionRules.DEFAULT.dailyEnergy() + "% per station."));
                rows.add(Row.info("You can keep earning goods after the bonus is full. Hand work spends energy. Each station recovers one energy per minute."));
                var rules = com.hexvane.eterniamod.hexplots.PlotRules.current();
                var personal = rules.player();
                rows.add(Row.info(String.format(java.util.Locale.US,
                    "You can own up to %d personal plots. Your first is free. Each extra plot costs %,d Crowns, or you can use a plot voucher.",
                    personal.maxPlots(),personal.extraPlotCrowns())));
                rows.add(Row.info(String.format(java.util.Locale.US,
                    "Each plot has room for %d house hexagons and %d production hexagons. After your free hexagons, each house hexagon costs %,d Crowns and each production hexagon costs %,d.",
                    personal.houseMax(),personal.productionMax(),personal.houseCrowns(),personal.productionCrowns())));
                rows.add(Row.info("Claim the level 10 reward on the free Foundations pass for one more free production hexagon on each personal plot."));
                rows.add(Row.info(String.format(java.util.Locale.US,
                    "Each production hexagon has room for %d stations. On each personal plot, you can place up to %d of each kind.",
                    personal.unitsPerHexagon(),personal.samePerPlot())));
                rows.add(Row.info("Open Production in your Journal and choose Leaderboards to see how your plot ranks for each station."));
                rows.add(Row.info("First place on each board earns its profession’s Champion title when the season ends. Tied plots all win. If a guild plot wins, every current member gets the title."));
                if (request.desk == Desk.JOURNAL && housing == null) rows.add(Row.info("Visit Bramble Hearthleaf in the Hub to claim your free plot."));
                yield new View("Housing Ledger", "Build and personalize your home. Purchases and placement tokens stay linked to your account.", rows, noFields(),
                    request.desk == Desk.JOURNAL
                        ? (housing == null ? buttons("Claim a plot", "external:HOUSING_CLAIM", "Housing inventory", "external:HOUSING_INVENTORY", "","")
                            : buttons("Housing inventory", "external:HOUSING_INVENTORY", "","", "", ""))
                        : buttons(housing == null ? "Claim a plot" : "Furnish my home", housing == null ? "external:HOUSING_CLAIM" : "external:HOUSING_MANAGE", "Architect's Ledger", "external:ARCHITECT_LEDGER", "",""), null);
            }
            case GUILD -> guildView(input);
            case FRIENDS -> new View("Friends", "Opening your friends.", List.of(), noFields(), buttons("", "", "", "", "", ""), null);
            case PARTY -> new View("Party", "Opening your party.", List.of(), noFields(), buttons("", "", "", "", "", ""), null);
            case MAIL -> mailView(input);
            case SHOP -> {
                var listings=services.market().search(input.one);services.accounts().findAll(listings.stream().map(MarketService.Listing::seller).toList());
                List<Row> rows = listings.stream().map(listing -> new Row(UiPresentation.itemName(listing.itemId()) + "\n" + listing.stock() + " in stock · " + name(listing.seller()) + " · " + listing.worldLabel(), "Visit shop", "shop_visit:" + listing.id()).image(listing.itemId()).price(listing.unitPrice())).toList();
                yield new View("Player shops", "Browse real listings, then visit the seller's house to buy. Sellers can be offline.", rows.isEmpty() ? List.of(Row.info("No active listings match this search.")) : rows,
                    new String[] {"Find an item", "", ""}, buttons("Search", "refresh", "Manage my shop", "external:SHOP_MANAGE", "Item desk", "external:ITEM_DESK"), null);
            }
            case SEASON -> seasonView(input);
            case QUESTS -> questJournal(request.world);
            case COLLECTION -> collectionView(input, request.hexWorld);
            case STORE -> new View("Crown Store", "Discover house styles, decorations, titles and pets. Spend Crowns from your account inside Eternia.",
                List.of(Row.info("Crowns are separate from the earned coins used in player shops.")),
                noFields(), buttons("Browse Crown Store", "external:STORE_OPEN", "", "", "", ""), null);
            case WORLDS -> new View("Choose your destination", "Travel through the hub's world-select portal, or use the destinations made available by the server.",
                List.of(Row.info("The hub connects housing, player services and adventure worlds."), Row.info("After more than 30 minutes offline, your next login returns you to a safe point in your home.")),
                noFields(), buttons("Select a world", "external:WORLD_SELECT", "Return to hub", "external:HUB_TRAVEL", "", ""), null);
            case NEWS -> deskView(Desk.CRIER);
            case RULES -> new View("Rules of the realm", "By continuing to play on Eternia, you agree to all of the rules of the realm.",
                com.hexvane.eterniamod.tutorial.RealmRules.all().stream().map(rule -> Row.info(rule)).toList(), noFields(), buttons("", "", "", "", "", ""), null);
            case COMING_SOON -> new View("Minigames — Coming Soon", "Minigames are being prepared for Eternia. There is no queue or entry fee yet.",
                List.of(Row.info("Explore, settle into your home, and earn season progress through normal activities while you wait.")), noFields(), buttons("Quest journal", "nav:QUESTS", "", "", "", ""), null);
        };
    }

    /** A Hub NPC's desk with the returning line prowl wrote for them (the guide waits for the tutorial first). */
    private View deskView(Desk desk) {
        View view = deskViewBase(desk);
        if (desk.identity == null) return view;
        String npc = com.hexvane.eterniamod.tutorial.HubDialogue.npcKey(desk.identity);
        if (npc == null) return view;
        boolean waiting = npc.equals(com.hexvane.eterniamod.domain.TutorialService.GUIDE) && !services.tutorial().state(actor).finished();
        return view.document(com.hexvane.eterniamod.tutorial.HubDialogue.key(npc, waiting ? "waiting" : "recurring"));
    }

    private View deskViewBase(Desk desk) {
        return switch (desk) {
            case GUIDE -> View.desk("Welcome to Eternia! I'm Prowl. Build a home, find your people and explore at your own pace.", List.of(
                new Tile("Getting started", "How plots, guilds and seasons work.", "charter", "nav:GREETER", true),
                new Tile("Starter toolkit", "Your housing deed and packing wand.", "toolkit", "intro_toolkit", false)));
            case STEWARD -> {
                boolean home = services.housing().home(Owner.player(actor)).isPresent();
                yield View.desk(home ? "Welcome back! Want to change something about your home, or find a new view?"
                        : "Welcome! Every adventurer gets a free plot, a starter house and one free move. Shall we find you a spot?", List.of(
                    home ? new Tile("Furnish my home", "Place your house, decorations and additions.", "housing", "external:HOUSING_MANAGE", true)
                        : new Tile("Claim a plot", "In the housing world, type /e claim and pick a green hexagon beside a road.", "plot", "external:HOUSING_CLAIM", true),
                    new Tile("Architect's Ledger", "Your plots, palettes, paths and waygate.", "ledger", "external:ARCHITECT_LEDGER", false),
                    new Tile("Housing storage", "Browse your house styles and decorations.", "storage", "external:HOUSING_INVENTORY", false),
                    new Tile("Home details", "Your plot, move credits and building rules.", "plot", "nav:HOUSING", false)));
            }
            case MARSHAL -> {
                boolean member = services.guilds().membership(actor).isPresent();
                List<Tile> tiles = new ArrayList<>();
                tiles.add(member ? new Tile("Your guild", "Members, roles and invitations.", "guild", "nav:GUILD", true)
                    : new Tile("Find a guild", "Start a guild or accept an invitation.", "guild", "nav:GUILD", true));
                tiles.add(new Tile("Guild estate", "Claim and furnish your guild's estate, roads and waygate.", "charter", "external:GUILD_HOUSING", false));
                if (member) tiles.add(new Tile("Notice board", "Guild notices and pinned plans.", "board", "guild_board", false));
                yield View.desk(guildEstateGuidance(), tiles);
            }
            case BROKER -> View.desk("Buying, selling or trading? Everything in the market goes through me.", List.of(
                new Tile("Browse player shops", "Find items listed by players across Eternia.", "market", "nav:SHOP", true),
                new Tile("My shop", "Stock your shelves and set your prices.", "storage", "external:SHOP_MANAGE", false),
                new Tile("Item desk", "Collect deliveries and stored items.", "parcel", "external:ITEM_DESK", false),
                new Tile("Trade with a player", "Swap items and coins safely.", "trade", "external:TRADE_DESK", false)));
            case GATEHOUSE -> {
                var names = new HashMap<String,String>();
                services.collection().definitions().forEach(item -> names.put(item.id(), item.name()));
                var board = com.hexvane.eterniamod.gatehouse.GatehouseBoard.load(services.seasons(), id -> names.getOrDefault(id, UiPresentation.contentName(id)), actor, Instant.now());
                yield View.desk(board.greeting(), List.of()).gate(board);
            }
            case GAMES -> View.desk("Minigames are on their way! Until then, your home and Season Pass are ready for you.", List.of(
                new Tile("Minigames", "Coming soon.", "games", "", true)));
            case CRIER -> View.desk("Find the latest from Eternia.", List.of(
                new Tile("Eternia website", "Get the website link in chat.", "worlds", "news_website", true),
                new Tile("Community Discord", "Get the Discord link in chat.", "board", "news_discord", false)));
            case ARMS -> View.desk("Welcome back. There have been no changes to our laws.", List.of(
                new Tile("Rules of the realm", "Read the rules every adventurer agrees to.", "charter", "nav:RULES", true)));
            case JOURNAL -> throw new IllegalStateException("The Journal has no desk home.");
        };
    }

    private View collectionView(Input input, boolean hexWorld) {
        Owner owner = Owner.player(actor);
        var definitions = services.collection().definitions();
        Map<String, CollectionService.Definition> catalog = new HashMap<>();
        definitions.forEach(definition -> catalog.put(definition.id(), definition));
        if (input.mode.equals("titles")) return titleView(catalog, services.collection().selection(actor), services.collection().ownedForTitleMenu(actor), definitions);
        if (input.mode.equals("ranks")) {
            String rank = RankMenu.open(input.focus);
            var rewards = services.ranks().rewards();
            var cards = RankMenu.entries(rank, rewards, catalog, UiPresentation::contentName).stream()
                .map(entry -> Row.card(entry.name(), entry.detail(), entry.look().isEmpty() ? "" : "View", entry.look(), entry.contentId())).toList();
            boolean shop = !websiteStore().isEmpty();
            return new View(RankMenu.name(rank), RankMenu.summary(rank, rewards, services.ranks().ranks(actor).contains(rank)), cards, noFields(),
                buttons(shop ? "See rank prices on the website" : "", shop ? "rank_store" : "", "", "", "", ""), null);
        }
        if(input.mode.equals("decorations") && VanillaFurniture.sets().containsKey(input.focus)) return furnitureSet(input.focus,"p");
        var grants = services.ownership().grants(owner);
        if (Set.of("", "houses", "modules", "decorations", "materials", "upgrades").contains(input.mode)) {
            List<Row> rows = new ArrayList<>();
            if(input.mode.equals("materials")) { rows.add(terrainBrush()); rows.add(smoothBrush()); rows.add(grassCutter()); }
            if(input.mode.equals("decorations")) rows.addAll(furnitureFolders());
            var props = com.hexvane.eterniamod.EterniaModPlugin.get().getPropCatalog();
            for (var item : com.hexvane.eterniamod.ui.CollectionInventory.summarize(grants,services.provenance().ownedInstances(owner),Instant.now())) {
                var propDef = item.contentId().startsWith("eternia:prop/") ? props.get(item.contentId().substring("eternia:prop/".length())) : null;
                if(propDef!=null && VanillaFurniture.includes(propDef.getId())) continue;
                if(com.hexvane.eterniamod.production.Professions.comingSoonProp(item.contentId())) continue;
                if(!com.hexvane.eterniamod.ui.CollectionCategories.matches(input.mode,item.contentId(),propDef))continue;
                var definition = catalog.get(item.contentId());
                String detail=item.contentId().equals("eternia:convenience/teleporter")?"\nUse Home Waygate in the Architect's Ledger while on your plot. Nothing needs placing.":"";
                String name=definition == null ? UiPresentation.contentName(item.contentId()) : definition.name();
                String availability=item.status()+(item.earliestExpiry()==null?"":" • Some expire on "+java.time.format.DateTimeFormatter.ofPattern("d MMM",java.util.Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC).format(item.earliestExpiry()));
                // Houses and decorations are placed straight from here, on the plot the player stands on.
                boolean house=item.contentId().startsWith("eternia:house/")&&item.unlocked();
                var building=house?com.hexvane.eterniamod.EterniaModPlugin.get().getBuildingCatalog().get(item.contentId().substring("eternia:house/".length())):null;
                if(building!=null && "guild".equals(building.getHousingKind())) {
                    rows.add(Row.card(name,availability+"\nPlace it from your guild's house list.","","",item.contentId()));
                    continue;
                }
                boolean prop=item.contentId().startsWith("eternia:prop/")&&(item.unlimited()||item.available()+item.packed()>0);
                if (!hexWorld && (house || prop || item.contentId().startsWith("eternia:path/") || item.contentId().startsWith("eternia:palette/"))) {
                    rows.add(Row.card(name, availability + "\nPlace it in a housing world.", "", "", item.contentId()));
                    continue;
                }
                if (item.unlocked() && (item.contentId().startsWith("eternia:path/") || item.contentId().startsWith("eternia:palette/"))) {
                    boolean path = item.contentId().startsWith("eternia:path/");
                    rows.add(Row.card(name, availability, path ? "Paint ground" : "Preview palette",
                        (path ? "home_path:" : "home_palette:") + item.contentId().substring(item.contentId().indexOf('/')+1), item.contentId()));
                    continue;
                }
                rows.add(Row.card(name,availability,house||prop?"Place":"",house||prop?"collection_place:"+item.contentId():"",item.contentId()));
            }
            if (input.mode.equals("materials")) {
                rows.removeIf(row -> switch (input.focus) {
                    case "paint" -> !row.route.startsWith("home_path:");
                    case "palettes" -> !row.route.startsWith("home_palette:");
                    case "tools" -> !(row.route.equals("home_terrain") || row.route.equals("home_smooth") || row.route.equals("home_cut_grass"));
                    default -> false;
                });
                return new View("Your materials", "Select a filter again to show all materials.",
                    rows.isEmpty() ? List.of(Row.info("No matching materials.")) : rows, noFields(),
                    buttons(input.focus.equals("paint") ? "Show all" : "Ground paint", "material_filter:paint",
                        input.focus.equals("palettes") ? "Show all" : "Palettes", "material_filter:palettes",
                        input.focus.equals("tools") ? "Show all" : "Brushes and tools", "material_filter:tools"), null);
            }
            String category=input.mode.isEmpty()?"houses":input.mode;
            return new View(category.equals("modules") ? "Your production stations" : "Your "+category, switch(category){
                case "houses"->"Homes you can build. Stand on your plot and press Place.";
                case "modules"->"Stand on your production hexagon and choose Place.";
                case "decorations"->"Furniture, garden treasures and additions for your home. Stand on your plot and press Place.";
                case "materials"->"Palettes and paths to make your home your own.";
                default->"Your plot upgrades, waygates and passes.";
            }, rows.isEmpty()?List.of(Row.info("Nothing in this collection yet.")):rows,noFields(),
                buttons("Open Home","external:HOUSING_INVENTORY","","","",""),null);
        }
        if(input.mode.equals("mounts")){
            String equipped = services.collection().selection(actor).mount();
            var rows=definitions.stream().filter(d->d.kind()==CollectionService.Kind.MOUNT&&services.ownership().owns(owner,d.id()))
                .map(d->Row.card(d.name(),d.id().equals(equipped)?"Equipped":"Ready to ride",d.id().equals(equipped)?"Ride":"Equip and ride","mount_summon:"+d.id(),d.id())).toList();
            return new View("Your mounts","Ride your mounts in the Hub, a housing world or an adventure world. Press H for your equipped mount. You can change the key in Controls.",rows.isEmpty()?List.of(Row.info("No mounts owned yet.")):rows,noFields(),buttons("","","","","",""),null);
        }

        if (input.mode.equals("pets"))
            return new View("Your pets", "Pick a pet to see it up close. One pet can follow you at a time.", List.of(), noFields(), buttons("", "", "", "", "", ""), null)
                .pets(PetMenu.load(services, actor));
        if (input.mode.equals("pet")) {
            var pets = services.collection().pets(owner);
            if (input.mode.equals("pet")) {
                var pet = pets.stream().filter(p -> p.id().toString().equals(input.focus)).findFirst().orElseThrow(() -> new IllegalArgumentException("Pet no longer belongs to your collection."));
                var definition = catalog.get(pet.contentId());
                boolean home = services.housing().home(owner).filter(slot -> slot.state() == HousingService.State.ACTIVE).isPresent();
                return new View(definition == null ? "Your pet" : definition.name(), "Choose one pet to follow you, or let it roam around your home.",
                    List.of(Row.info("Current home: " + UiPresentation.friendlyId(pet.assignment())), Row.info("Only one personal pet can follow you at a time.")), noFields(),
                    buttons("Assign follower", "pet_follow", "Assign to home", home ? "pet_home" : "", "Clear assignment", "pet_unassign"), null);
            }
            List<Row> rows = new ArrayList<>();
            for (var pet : pets) {
                var definition = catalog.get(pet.contentId());
                rows.add(Row.card(definition == null ? UiPresentation.contentName(pet.contentId()) : definition.name(), UiPresentation.friendlyId(pet.assignment()), "Manage pet", "pet_view:" + pet.id(),pet.contentId()));
            }
            for (var grant : grants) {
                var definition = catalog.get(grant.contentId());
                if (definition == null || definition.kind() != CollectionService.Kind.PET || grant.revoked()
                    || grant.validUntil() != null && !grant.validUntil().isAfter(Instant.now())) continue;
                Set<Long> used = new HashSet<>();
                pets.stream().filter(pet -> pet.sourceGrant().equals(grant.id())).forEach(pet -> used.add(pet.sourceIndex()));
                long next = 0;
                while (used.contains(next)) next++;
                if (next < grant.quantity()) rows.add(Row.card(definition.name(),"Ready to welcome", "Add pet", "pet_adopt:" + grant.id() + ":" + next,grant.contentId()));
            }
            return new View("Your pets", "Choose a companion from your pets, or welcome a new pet from your collection.",
                rows.isEmpty() ? List.of(Row.info("You do not own any pets yet.")) : rows, noFields(),
                buttons("","", "", "", "", ""), null);
        }
        var selection = services.collection().selection(actor);
        List<Row> rows = new ArrayList<>();
        for (var definition : definitions) {
            boolean title=definition.kind()==CollectionService.Kind.PREFIX_TITLE||definition.kind()==CollectionService.Kind.SUFFIX_TITLE;
            if((input.mode.equals("titles")?!title:definition.kind()!=CollectionService.Kind.OUTFIT&&definition.kind()!=CollectionService.Kind.WEARABLE)||!services.ownership().owns(owner,definition.id()))continue;
            String selected = switch (definition.kind()) {
                case PREFIX_TITLE -> selection.prefix(); case SUFFIX_TITLE -> selection.suffix(); case OUTFIT -> selection.outfit();
                case WEARABLE -> selection.wearables().getOrDefault(definition.slot(), ""); case PET, MOUNT -> "";
            };
            boolean equipped = definition.id().equals(selected);
            rows.add(Row.card(definition.name(),equipped?"Equipped":collectionKind(definition.kind()),equipped?"Unequip":"Equip",equipped?"collection_clear:"+definition.kind()+":"+definition.slot():"collection_equip:"+definition.id(),definition.id()));
        }
        return new View(input.mode.equals("titles")?"Your titles":"Your wardrobe",input.mode.equals("titles")?"Pair a prefix and suffix to make your name your own.":"Choose a look to wear on your adventures.",
            rows.isEmpty()?List.of(Row.info("Nothing in this collection yet.")):rows,noFields(),buttons("","","","","",""),null);
    }

    /** The website's store page, or empty when this server has no website. */
    private static String websiteStore() {
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        String url = plugin == null || plugin.getRuntimeConfig() == null ? "" : plugin.getRuntimeConfig().websiteUrl();
        return url.isBlank() ? "" : url.replaceAll("/+$", "") + "/store";
    }

    /** Your name as chat shows it, then your prefix titles and suffix titles, each in its own chat colour. */
    private View titleView(Map<String,CollectionService.Definition> catalog,CollectionService.Selection selection,Set<String> owned,List<CollectionService.Definition> definitions){
        var colours=com.hexvane.eterniamod.collections.TitleColors.get();
        String prefix=selection.prefix()==null?"":selection.prefix(),suffix=selection.suffix()==null?"":selection.suffix();
        String name=services.accounts().find(actor).map(a->a.displayName()).orElse("You");
        String shown=(prefix.isEmpty()?"":selectionName(catalog,prefix,"")+" ")+name+(suffix.isEmpty()?"":" "+selectionName(catalog,suffix,""));
        var rows=new ArrayList<Row>();
        rows.add(Row.titlePreview(shown,colours.forWorn(prefix.isEmpty()?null:prefix,suffix.isEmpty()?null:suffix),prefix));
        for(var kind:List.of(CollectionService.Kind.PREFIX_TITLE,CollectionService.Kind.SUFFIX_TITLE)){
            var titles = definitions.stream().filter(d -> d.kind() == kind)
                .sorted(Comparator.comparing((CollectionService.Definition d) -> !owned.contains(d.id()))
                    .thenComparing(CollectionService.Definition::name, String.CASE_INSENSITIVE_ORDER)).toList();
            rows.add(Row.titleHeading(kind==CollectionService.Kind.PREFIX_TITLE?"Prefix titles · before your name":"Suffix titles · after your name",titles.stream().filter(d -> owned.contains(d.id())).count()));
            String worn=kind==CollectionService.Kind.PREFIX_TITLE?prefix:suffix;
            for (var d : titles) {
                boolean on = owned.contains(d.id()) && d.id().equals(worn);
                String route = on ? "collection_clear:"+d.kind()+":"+d.slot() : owned.contains(d.id()) ? "collection_equip:"+d.id() : "";
                rows.add(Row.title(d.id(), d.name(), on, route));
            }
        }
        return new View("Your titles","Wear one prefix and one suffix. Your name shows in the colour of your prefix, or of your suffix when you wear no prefix.",rows,noFields(),buttons("","","","","",""),null);
    }

    private boolean commandsMode() { return section == Section.COLLECTION && mode.startsWith("commands"); }

    private void commandRoute(String route) {
        commandRoute(route, false);
    }

    private void commandRoute(String route, boolean confirmed) {
        if (route.equals("collection_view:commands")) { mode = "commands"; focus = ""; one = two = ""; previewContent = ""; page = 0; showCommands(""); return; }
        if (!commandsMode()) return;
        if (route.startsWith("cmd_group:")) {
            try { commandGroup = CommandCatalog.Group.valueOf(route.substring(10)); } catch (IllegalArgumentException unknown) { return; }
            mode = "commands"; one = ""; showCommands(""); return;
        }
        if (route.equals("cmd_search")) { showCommands(""); return; }
        if (route.equals("cmd_clear")) { one = ""; showCommands(""); return; }
        if (route.startsWith("cmd_name:")) { one = route.substring(9); showCommands(""); return; }
        CommandCatalog.Entry entry;
        try { entry = CommandCatalog.ENTRIES.get(Integer.parseInt(route.equals("cmd_typed") ? focus : route.substring(route.indexOf(':') + 1))); }
        catch (RuntimeException unknown) { return; }
        // The player's permissions are asked again here, not taken from the list on screen.
        if (!CommandCatalog.permitted(playerRef, entry)) { showCommands("You cannot use that command right now."); return; }
        if (route.startsWith("cmd_pick:") && entry.needsInput()) { mode = "commands_pick"; focus = Integer.toString(CommandCatalog.ENTRIES.indexOf(entry)); one = two = ""; showCommands(""); return; }
        if (route.startsWith("cmd_run:") && !entry.needsInput()) {
            if (!confirmed && entry.typed().equals("/e party disband")) {
                pending = new Pending(route, input(), "Disband your party? Everyone in it will leave.");
                generation++; rebuild(); return;
            }
            runCommand(entry, entry.line("")); return;
        }
        if (route.equals("cmd_typed") && entry.needsCode()) {
            String code = one.strip();
            if (!code.matches("[A-Fa-f0-9]{32}")) { showCommands("Paste the full code from your creator."); return; }
            runCommand(entry, entry.line(code));
            return;
        }
        if (!route.equals("cmd_typed")) return;
        String name = one.strip();
        if (entry.needsName()) {
            boolean online = !name.isEmpty() && name.chars().noneMatch(Character::isWhitespace) && com.hypixel.hytale.server.core.universe.Universe.get().getPlayers().stream()
                .anyMatch(player -> player.getUsername().equalsIgnoreCase(name));
            if (!online && !CommandCatalog.validName(name)) { showCommands("Choose a player or type a name first."); return; }
        }
        if (entry.needsMessage()) {
            String message = (entry.needsName() ? two : one).strip();
            if (message.isEmpty() || com.hexvane.eterniamod.chat.ChatText.problem(message).isPresent()) {
                showCommands("Write a message on one line using up to 500 characters."); return;
            }
            runCommand(entry, entry.line(name) + " " + message);
        } else if (entry.needsName()) runCommand(entry, entry.line(name));
    }

    /**
     * Runs a command for the player as if typed. A command that opens its own page replaces the Journal;
     * closing first would leave that page's buttons dead, so the Journal only closes for the others.
     */
    private void runCommand(CommandCatalog.Entry entry, String line) {
        if (!entry.opensPage()) close();
        com.hypixel.hytale.server.core.command.system.CommandManager.get().handleCommand(playerRef, line);
    }

    private void showCommands(String notice) {
        allowedCommands = CommandCatalog.ENTRIES.stream().filter(entry -> CommandCatalog.permitted(playerRef, entry)).toList();
        view = commandView();
        status = notice;
        generation++; rebuild();
    }

    private View commandView() {
        if (mode.equals("commands_pick")) {
            CommandCatalog.Entry entry;
            try { entry = CommandCatalog.ENTRIES.get(Integer.parseInt(focus)); } catch (RuntimeException unknown) { mode = "commands"; return commandView(); }
            String typed = one.strip();
            if (entry.needsCode()) return new View(entry.typed(), entry.does(), List.of(), new String[] {"Creator code", "", ""},
                buttons("Redeem", "cmd_typed", "Back", "collection_view:commands", "", ""), null);
            if (entry.needsMessage() && !entry.needsName()) return new View(entry.typed(), entry.does(), List.of(), new String[] {"Message", "", ""},
                buttons("Send", "cmd_typed", "Back", "collection_view:commands", "", ""), null);
            List<Row> rows = new ArrayList<>();
            var online = com.hypixel.hytale.server.core.universe.Universe.get().getPlayers().stream()
                .filter(player -> !player.getUuid().equals(actor) && !playerRef.getHiddenPlayersManager().isPlayerHidden(player.getUuid())
                    && !player.getHiddenPlayersManager().isPlayerHidden(actor))
                .map(PlayerRef::getUsername).sorted(String.CASE_INSENSITIVE_ORDER).toList();
            for (String name : online) {
                boolean chosen = name.equalsIgnoreCase(typed);
                rows.add(new Row(name, chosen ? "Chosen" : "Choose", chosen ? "" : "cmd_name:" + name));
            }
            if (rows.isEmpty()) rows.add(Row.info("Nobody else is online right now. You can still type a name."));
            String shown = CommandCatalog.validName(typed) ? typed : "NAME";
            if (entry.needsMessage()) return new View(entry.typed(), "Choose a recipient or type their name. Only you and the recipient see the message in chat.",
                rows, new String[] {"Recipient", "Private message", ""}, buttons("Send", "cmd_typed", "Back", "collection_view:commands", "", ""), null);
            return new View(entry.typed(), entry.does() + " Choose an online player, or type a name.\nWill run:  /" + entry.line(shown), rows, new String[] {"Or type a name", "", ""},
                buttons("Run", "cmd_typed", "Back", "collection_view:commands", "", ""), null);
        }
        List<Row> rows = new ArrayList<>();
        for (var entry : CommandCatalog.shown(allowedCommands, commandGroup, one))
            rows.add(new Row(entry.typed() + "\n" + entry.does(), entry.needsInput() ? "Choose" : "Run", (entry.needsInput() ? "cmd_pick:" : "cmd_run:") + CommandCatalog.ENTRIES.indexOf(entry)));
        if (rows.isEmpty()) rows.add(Row.info(one.isBlank() ? "There are no commands for you here yet." : "No command matches that search."));
        return new View(one.isBlank() ? commandGroup.label : "Search results", "Press Run to use a command now, or type it in chat starting with a slash. /e is short for /eternia.", rows,
            new String[] {"Search", "", ""}, buttons("Search", "cmd_search", one.isBlank() ? "" : "Show all", one.isBlank() ? "" : "cmd_clear", "", ""), null);
    }

    /** The group buttons above the command list; none is lit while a search is shown. */
    private void commandGroups(UICommandBuilder commands, UIEventBuilder events) {
        commands.append("#Rows", "EterniaMod/CommandGroups.ui");
        for (var group : CommandCatalog.Group.values()) {
            String id = "#Rows[0] #Group" + group.name().charAt(0) + group.name().substring(1).toLowerCase(java.util.Locale.ROOT);
            boolean on = one.isBlank() && group == commandGroup;
            String label = group.label + "  " + allowedCommands.stream().filter(entry -> entry.group() == group).count();
            commands.set(id + "On.Visible", on); commands.set(id + ".Visible", !on);
            commands.set(id + "On.Text", label); commands.set(id + ".Text", label);
            commands.set(id + ".Disabled", busy);
            if (!on) bind(events, id, "cmd_group:" + group.name());
        }
    }

    private void titleRow(UICommandBuilder commands,UIEventBuilder events,String selector,Row row){
        String colour=row.contentId.startsWith("#")?row.contentId:com.hexvane.eterniamod.collections.TitleColors.get().of(row.contentId);
        if(colour==null)colour=DEFAULT_TITLE_COLOUR;
        switch(row.goal){
            case "title-preview"->{commands.append("#Rows","EterniaMod/TitlePreview.ui");commands.set(selector+" #PreviewName.TextSpans",Message.raw(row.text).color(colour));commands.set(selector+" #FounderBadge.Visible",com.hexvane.eterniamod.collections.Titles.hasFounderBadge(row.label));}
            case "title-heading"->{commands.append("#Rows","EterniaMod/TitleHeading.ui");commands.set(selector+" #HeadingText.Text",row.text);commands.set(selector+" #HeadingCount.Text",row.count+" owned");}
            default->{
                commands.append("#Rows","EterniaMod/TitleRow.ui");
                commands.set(selector+" #FounderBadge.Visible",com.hexvane.eterniamod.collections.Titles.hasFounderBadge(row.contentId));
                if (row.count > 0) commands.setObject(selector+".Background",new com.hypixel.hytale.server.core.ui.PatchStyle().setColor(com.hypixel.hytale.server.core.ui.Value.of("#304d46")));
                String icon = com.hexvane.eterniamod.collections.Titles.collectionIcon(row.contentId);
                if (icon != null) {
                    commands.set(selector+" #TitleIcon.ItemId",icon);
                    commands.set(selector+" #TitleIcon.Visible",true);
                }
                commands.setObject(selector+" #TitleColour.Background",new com.hypixel.hytale.server.core.ui.PatchStyle().setColor(com.hypixel.hytale.server.core.ui.Value.of(colour)));
                commands.set(selector+" #TitleText.TextSpans",Message.raw(row.text).color(colour));
                commands.set(selector+" #TitleSource.TextSpans",com.hexvane.eterniamod.collections.Titles.description(row.contentId));
                commands.set(selector+" #TitleWorn.Text",row.route.isEmpty()?"Locked":row.count>0?"Wearing":"");
                commands.set(selector+" #RowAction.Text",row.label);
                boolean action=!row.route.isEmpty()&&allowed(row.route);commands.set(selector+" #RowAction.Visible",action);commands.set(selector+" #RowAction.Disabled",busy);
                if(action)bind(events,selector+" #RowAction",row.route);
            }
        }
    }

    /** Chat's own text colour, for titles that have none of their own. */
    private static final String DEFAULT_TITLE_COLOUR="#f0e8d5";

    private static String selectionName(Map<String,CollectionService.Definition> catalog,String id,String fallback){return id==null||id.isBlank()?fallback:catalog.containsKey(id)?catalog.get(id).name():UiPresentation.contentName(id);}

    private static String collectionKind(CollectionService.Kind kind) {
        return switch (kind) { case PREFIX_TITLE -> "Prefix title"; case SUFFIX_TITLE -> "Suffix title"; case OUTFIT -> "Outfit"; case WEARABLE -> "Wearable"; case PET -> "Pet"; case MOUNT -> "Mount"; };
    }

    private static String guildEstateGuidance() {
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        return com.hexvane.eterniamod.hexplots.HexPlotSettings.current().guildEstateGuidance(plugin != null && plugin.getRuntimeConfig().local());
    }

    private View guildView(Input input) {
        var membership = services.guilds().membership(actor);
        if (membership.isEmpty()) return new View("Find your guild", "Create a guild, or press Accept invite to join the guild that invited you. " + guildEstateGuidance(),
            List.of(Row.info("Guilds provide shared housing, roles, trading shortcuts and member conveniences.")), new String[] {"Guild name", "Invitation code", ""},
            buttons("Create guild", "guild_create", "Accept invite", "guild_accept", "",""), null);
        UUID guild = membership.get().guildId();
        String guildName = services.guilds().find(guild).map(GuildService.Guild::name).orElse("Your guild");
        boolean edit = services.guilds().can(actor, guild, "role.edit");
        if(input.mode.equals("member")) {
            var selected=services.guilds().roster(actor).stream().filter(member->member.playerId().toString().equals(input.focus)).findFirst().orElse(null);
            if(selected==null)return new View("Member no longer present","This player is no longer in the guild. Refresh the roster to choose another member.",List.of(),noFields(),buttons("Members","back","","","",""),null);
            var roles=services.guilds().roles(actor);var ownRole=roles.stream().filter(role->role.id().equals(membership.get().role())).findFirst().orElseThrow();
            var selectedRole=roles.stream().filter(role->role.id().equals(selected.role())).findFirst().orElseThrow();
            boolean lower=ownRole.rank()<selectedRole.rank();boolean transfer=!selected.playerId().equals(actor)&&services.guilds().can(actor,guild,"leadership.transfer");
            List<Row> rows=new ArrayList<>();rows.add(Row.info(guildName+" • "+selectedRole.name()+" • "+online(selected.playerId())));
            rows.add(new Row("Return to the current member roster.","Members","back"));
            if(lower&&services.guilds().can(actor,guild,"member.role.assign"))for(var role:roles)if(GuildService.mayGrant(ownRole.rank(),ownRole.capabilities(),role))rows.add(new Row(role.name()+" · "+role.capabilities().size()+" permissions",role.id().equals(selected.role())?"Current role":"Assign",role.id().equals(selected.role())?"":"guild_assign_select:"+role.id()));
            return new View(name(selected.playerId()),"Choose a role below. Removing this member or transferring leadership needs your confirmation.",rows,noFields(),
                buttons("Members","back","Remove member",lower&&services.guilds().can(actor,guild,"member.remove")?"guild_remove":"","Transfer leadership",transfer?"guild_transfer":""),null);
        }
        if (input.mode.equals("roles")) {
            List<Row> rows = services.guilds().roles(actor).stream().map(role -> new Row(role.name() + " • " + role.capabilities().size() + " permissions • rank " + role.rank(), edit ? "Edit / copy" : "View", "role_select:" + role.id())).toList();
            return new View(guildName + " / Roles", "Each role decides what its members may do. Copy a built in role to make your own.", rows, noFields(),
                buttons("New role", edit ? "new_role" : "", "Members", "guildpage:tab:MEMBERS", "Guild land", "guildpage:tab:LAND"), null);
        }
        if (input.mode.equals("role_edit")) {
            GuildService.Role role = input.focus.isEmpty() ? null : services.guilds().roles(actor).stream().filter(r -> r.id().equals(input.focus)).findFirst().orElseThrow(() -> new IllegalArgumentException("Role no longer exists."));
            Set<String> caps = draftCapabilities == null && role != null ? role.capabilities() : input.capabilities;
            List<Row> rows = EDITABLE_CAPABILITIES.stream().map(cap -> new Row(UiPresentation.capability(cap), caps.contains(cap) ? "Allowed" : "Not allowed", edit ? "cap:" + cap : "")).toList();
            return new View(guildName + " / Permission editor", "Use Next to inspect every permission. Saving a built-in template creates a custom copy. Leader-only powers cannot be delegated.", rows,
                edit ? new String[] {"", "Role name", "Role priority"} : noFields(), buttons("Save role", edit ? "role_save" : "", "Role list", "guild_roles", "", ""), role);
        }
        List<Row> rows = new ArrayList<>();
        rows.add(new Row("Guild notices and pinned plans. Live chat: /e guildchat <message>","Notice board",services.guilds().can(actor,guild,"board.read")?"guild_board":""));
        var roleNames=new HashMap<String,String>();services.guilds().roles(actor).forEach(role->roleNames.put(role.id(),role.name()));
        var roster=services.guilds().roster(actor);services.accounts().findAll(roster.stream().map(GuildService.Membership::playerId).toList());
        for (var member : roster) rows.add(new Row(name(member.playerId()) + " · " + online(member.playerId())+"\n"+roleNames.getOrDefault(member.role(),UiPresentation.friendlyId(member.role())), "Manage", "member_select:" + member.playerId()));
        rows.add(membership.get().role().equals("leader")?Row.info("To leave, select another member and transfer leadership first."):new Row("Leave guild; attached plots have a 48-hour return grace period.", "Leave guild", "guild_leave"));
        return new View(guildName, "Your role: " + roleNames.get(membership.get().role()) + ". Invite a player, or select a member to manage their role.", rows,
            new String[] {"Invite player", "", ""}, buttons("Send invitation", services.guilds().can(actor, guild, "member.invite") ? "guild_invite" : "",
                "Notice board", "guild_board", "Guild house", "external:GUILD_HOUSING"), null);
    }

    private static String online(UUID player) {
        var universe=com.hypixel.hytale.server.core.universe.Universe.get();
        return universe!=null&&universe.getPlayer(player)!=null?"Online":"Offline";
    }

    private View mailView(Input input) {
        var inbox = services.mail().inbox(actor);
        services.accounts().findAll(inbox.stream().map(MailService.Message::sender).toList());
        List<Row> rows=inbox.stream().sorted(Comparator.comparing(MailService.Message::sentAt).reversed()).map(mail->new Row((mail.read()?"":"NEW · ")+mail.subject()+"\nFrom "+name(mail.sender()),"Read","mail_read:"+mail.id())).toList();
        if(rows.isEmpty())rows=List.of(Row.info("Your mailbox is empty. A new adventure is a good reason to write to someone."));
        if(input.mode.equals("compose"))return new View("Write a letter","Your items are attached in the next step, before the letter is sent.",rows,new String[]{"To player","Subject","Your message"},buttons("Add attachments","mail_send","Inbox","back","",""),null);
        if (input.mode.equals("message")) {
            var mail = inbox.stream().filter(m -> m.id().equals(input.focus)).findFirst();
            if (mail.isEmpty()) return new View("Message unavailable", "This message was archived or is no longer in your inbox.", List.of(), noFields(), buttons("Mailbox", "back", "", "", "", ""), null);
            var message = mail.get();
            return new View(message.subject(), "From " + name(message.sender()) + " · " + message.sentAt().toString().substring(0,10) + " · " + message.attachments().size() + " attached stacks", rows, noFields(),
                buttons(message.claimed() ? "Collected" : "Collect attachments", message.claimed() ? "" : "mail_claim", "Archive", message.claimed() ? "mail_archive" : "", "Write a letter", "mail_compose"), null).document(message.body());
        }
        return new View("Your mailbox", "Letters and parcels from your fellow adventurers.", rows,
            noFields(), buttons("Write a letter", "mail_compose", "Collect all", "mail_claim_all", "Deliveries", "external:ITEM_DESK"), null).document("Choose a letter to read it here.\n\nMessages and attached items stay safe while you are offline. Collect an attachment whenever your inventory has room.");
    }

    /** Townspeople not met yet, as optional quests with a topic header (Guild Building: visit Garrick...). */
    private List<Row> townspeopleQuests(String world) {
        var tutorial=services.tutorial().state(actor);
        if(tutorial.finished())return List.of();
        var rows=new ArrayList<Row>();
        for(var quest:com.hexvane.eterniamod.tutorial.HubDialogue.optionalQuests(tutorial, com.hexvane.eterniamod.setup.ManagedHubServices.tutorialRoute(world)))
            rows.add(new Row(quest.header()+"\n"+quest.detail(),"",(tutorial.untracked().contains(quest.npc()) ? "town_track:" : "town_untrack:") + quest.npc(),List.of(),"",0,0,0,quest.item(),-1));
        return rows;
    }

    private View questJournal(String world) {
        var active=services.seasons().progress(actor).stream().filter(SeasonService.Progress::active).findFirst();
        var meet=townspeopleQuests(world);
        if(active.isEmpty())return new View("Quest journal","Choose an active Season Pass to begin earning quest XP."+(meet.isEmpty()?"":" Visit the townspeople below to finish your Hub tour."),meet,noFields(),buttons("Choose pass","nav:SEASON",meet.isEmpty()?"":"Pin all",meet.isEmpty()?"":"quest_pin_all","",""),null);
        var pass=active.get();
        var rows=new ArrayList<Row>(meet);
        rows.addAll(questRows(pass.id(), true));
        return new View("Quest journal",pass.name()+" · Daily quests reset at 00:00 UTC. Weekly quests reset Monday at 00:00 UTC. Play in Adventure mode. Quest rewards arrive automatically.",rows.isEmpty()?List.of(Row.info("No quests have been published for this pass.")):rows,noFields(),buttons("Pin all","quest_pin_all","Season Passes","nav:SEASON","",""),null);
    }

    private List<Row> questRows(String season, boolean active) {
        var pinned = active ? services.seasons().pinnedQuests(List.of(actor)).get(actor) : null;
        return services.seasons().quests(actor, season).stream().map(progress -> {
            var quest = progress.quest();
            boolean canPin = active && !progress.completed();
            boolean selected = pinned != null && pinned.stream().anyMatch(pin -> pin.quest().id().equals(quest.id()));
            return new Row(UiPresentation.questTitle(quest), selected ? "Unpin" : "Pin to HUD",
                canPin ? (selected ? "quest_unpin:" : "quest_pin:") + quest.id() : "", List.of(),
                UiPresentation.questGoal(quest), progress.count(), quest.required(), quest.bonusXp(), "", quest.coins());
        }).toList();
    }

    private View seasonView(Input input) {
        var progress = services.seasons().progress(actor);
        var definitions = new HashMap<String,SeasonService.Definition>();
        services.seasons().definitions().forEach(definition -> definitions.put(definition.id(), definition));
        var names = new HashMap<String,String>();
        services.collection().definitions().forEach(item -> names.put(item.id(), item.name()));
        java.util.function.Function<String,String> name = id -> names.getOrDefault(id, UiPresentation.contentName(id));
        // progress() lists the passes on offer; definitions() also holds hidden ones, which no player screen may show.
        var offered = progress.stream().map(SeasonService.Progress::id).filter(definitions::containsKey).toList();
        String pass = SeasonHall.open(input.focus, offered);
        if (pass.isEmpty()) {
            var banners = progress.stream().filter(p -> definitions.containsKey(p.id())).map(p -> SeasonHall.banner(definitions.get(p.id()), p, services.seasons().claimedRewards(actor, definitions.get(p.id())), name)).toList();
            return new View("Season Passes", "Choose a banner to see every reward. Your active pass earns XP while you play, and every pass stays yours forever.", banners.isEmpty() ? List.of(Row.info("No season has been published yet.")) : List.of(),
                noFields(), buttons("", "", "", "", "", ""), null).season(banners.isEmpty() ? null : SeasonHall.Screen.hall(banners)).nav(new SeasonNav("", false, false));
        }
        var current = progress.stream().filter(p -> p.id().equals(pass)).findFirst().orElseThrow(() -> new IllegalArgumentException("Season is not available."));
        var earn = SeasonHall.earn(services.seasons().dailyXp(actor, pass));
        var nav = new SeasonNav(pass, offered.size() == 1, !earn.isEmpty());
        if (input.mode.equals("quests")) {
            var quests = questRows(pass, current.active());
            return new View(current.name() + " · Quests", "Complete these goals while you explore. Quest rewards arrive automatically.", quests.isEmpty() ? List.of(Row.info("No quests have been added to this pass yet.")) : quests,
                noFields(), buttons(current.active()?"Active pass":"Activate pass",current.active()?"":"season_activate","","","",""),null).progress(current).nav(nav);
        }
        var definition = definitions.get(pass);
        var claimed = services.seasons().claimedRewards(actor, definition);
        var quests = services.seasons().quests(actor, pass).stream()
            .sorted(Comparator.comparing(SeasonService.QuestProgress::completed))
            .limit(4).map(q -> SeasonHall.quest(q, UiPresentation.questTitle(q.quest()), UiPresentation.questGoal(q.quest()))).toList();
        var screen = new SeasonHall.Screen(List.of(), SeasonHall.banner(definition, current, claimed, name), SeasonHall.tiles(definition, current, claimed, name), quests, input.mode.equals("xp") ? earn : List.of());
        return new View(current.name(), (current.active() ? "This is your active pass." : "Activate this pass to earn XP for it.") + (current.paid() ? " Both tracks are yours." : (" The premium pass unlocks the second track. " + com.hexvane.eterniamod.seasonsales.SeasonSaleText.note(services.seasons().saleStatus(current.id()))).stripTrailing()),
            List.of(), noFields(), buttons(current.active() ? "" : "Activate pass", current.active() ? "" : "season_activate", "", "", "", ""), null).season(screen).nav(nav);
    }

    private static String bounded(String value, int length) { return value.length() <= length ? value : value.substring(0, length); }
    private static String[] noFields() { return new String[] {"", "", ""}; }
    private static Button[] buttons(String a, String ar, String b, String br, String c, String cr) { return new Button[] {new Button(a, ar), new Button(b, br), new Button(c, cr)}; }
    private record Button(String label, String route) { static final Button NONE = new Button("", ""); }
    private record Row(String text,String label,String route,List<Row> cells,String goal,long count,long total,long xp,String contentId,long coins) {
        Row(String text,String label,String route){this(text,label,route,List.of(),"",0,0,0,"",-1);}
        Row image(String id){return new Row(text,label,route,cells,goal,count,total,xp,id,coins);}
        Row price(long amount){return new Row(text,label,route,cells,goal,count,total,xp,contentId,amount);}
        static Row info(String text){return new Row(text,"","");}
        static Row titlePreview(String name,String colour,String prefix){return new Row(name,prefix,"",List.of(),"title-preview",0,0,0,colour==null?DEFAULT_TITLE_COLOUR:colour,-1);}
        static Row titleHeading(String text,long count){return new Row(text,"","",List.of(),"title-heading",count,0,0,"",-1);}
        static Row title(String id,String name,boolean worn,String route){return new Row(name,worn?"Remove":"Wear",route,List.of(),"title",worn?1:0,0,0,id,-1);}
        static Row card(String title,String detail,String action,String route,String image){return new Row(title,action,route,List.of(),detail,0,0,0,image,-1);}
        static Row rewards(String level,Row free,Row paid){return new Row(level,"","",List.of(free,paid),"",0,0,0,"",-1);}
    }
    private record Input(String one, String two, String three, String mode, String focus, Set<String> capabilities) {}
    private record Request(Section section, Input input, Desk desk, boolean home, boolean hexWorld, boolean adventure, String world) {}
    private record Tile(String title,String detail,String icon,String route,boolean primary) {}
    /** The open pass ("" for the hall of banners), whether it is the only one, and whether it has ways to earn XP to show. */
    private record SeasonNav(String pass, boolean only, boolean ways) {}
    private record View(String title,String description,List<Row> rows,String[] fields,Button[] buttons,GuildService.Role role,String document,long progress,long progressTotal,String progressLabel,List<Tile> tiles,SeasonHall.Screen season,com.hexvane.eterniamod.gatehouse.GatehouseBoard gate,PetMenu.Screen pets,SeasonNav seasonNav) {
        View(String title,String description,List<Row> rows,String[] fields,Button[] buttons,GuildService.Role role){this(title,description,rows,fields,buttons,role,"",0,0,"",List.of(),null,null,null,null);}
        View document(String value){return new View(title,description,rows,fields,buttons,role,value,progress,progressTotal,progressLabel,tiles,season,gate,pets,seasonNav);}
        View season(SeasonHall.Screen value){return new View(title,description,rows,fields,buttons,role,document,progress,progressTotal,progressLabel,tiles,value,gate,pets,seasonNav);}
        View gate(com.hexvane.eterniamod.gatehouse.GatehouseBoard value){return new View(title,description,rows,fields,buttons,role,document,progress,progressTotal,progressLabel,tiles,season,value,pets,seasonNav);}
        static View desk(String greeting,List<Tile> tiles){return new View("",greeting,List.of(),noFields(),EterniaServicesPage.buttons("","","","","",""),null,"",0,0,"",tiles,null,null,null,null);}
        View progress(SeasonService.Progress value){return new View(title,description,rows,fields,buttons,role,document,value.xp(),value.totalXp(),"Level "+value.level()+"  ·  "+value.xp()+" / "+value.totalXp()+" XP"+(value.active()?"  ·  Active pass":""),tiles,season,gate,pets,seasonNav);}
        View pets(PetMenu.Screen value){return new View(title,description,rows,fields,buttons,role,document,progress,progressTotal,progressLabel,tiles,season,gate,value,seasonNav);}
        View nav(SeasonNav value){return new View(title,description,rows,fields,buttons,role,document,progress,progressTotal,progressLabel,tiles,season,gate,pets,value);}
        static View empty(String title, String description) { return new View(title, description, List.of(), noFields(), EterniaServicesPage.buttons("Retry", "refresh", "", "", "", ""), null); }
    }
    private record Loaded(View view, String notice, boolean trackerVisible) {}
    private record Pending(String route, Input input, String explanation) {}

    public static final class Data {
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (data, value) -> data.action = value, data -> data.action).add()
            .append(new KeyedCodec<>("@Search", Codec.STRING), (data, value) -> data.search = value, data -> data.search).add()
            .append(new KeyedCodec<>("@One", Codec.STRING), (data, value) -> data.one = value, data -> data.one).add()
            .append(new KeyedCodec<>("@Two", Codec.STRING), (data, value) -> data.two = value, data -> data.two).add()
            .append(new KeyedCodec<>("@Three", Codec.STRING), (data, value) -> data.three = value, data -> data.three).add()
            .append(new KeyedCodec<>("@Ticked", Codec.BOOLEAN), (data, value) -> data.ticked = value, data -> data.ticked).add().build();
        public String action, one, two, three, search;
        public Boolean ticked;
    }
}
