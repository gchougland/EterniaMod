package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.ui.UiAnchors;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.event.events.player.RemovedPlayerFromWorldEvent;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;

/**
 * The production HUD: the haul counter while goods fly, a banner for big moments, the Rush meter while working by
 * hand, and a small tracker of the plot's stations. It shows only what is happening and goes away on its own.
 * World thread only.
 */
final class ProductionHud extends CustomUIHud {
    static final String ID = "eternia:production";
    static final int SLOTS = 6, BAR = 216, RUSH_BAR = 232;
    private static final Map<UUID, View> VIEWS = new ConcurrentHashMap<>();
    private Display sent;

    record Display(String haulNumber, String haulNote, String haulWord, String bannerTitle, String bannerText,
                   int rushWidth, int energy, List<Slot> slots, boolean tutorialVisible) {}

    /** What one player should see right now. Times are {@link System#currentTimeMillis()} deadlines, 0 for hidden. */
    static final class View {
        boolean tutorialVisible;
        String haulNumber = "", haulNote = "", haulWord = "";
        long haulUntil;
        String bannerTitle = "", bannerText = "";
        long bannerUntil;
        private Station workedStation;
        int energy;
        long rushUntil;
        List<Slot> slots = List.of();

        Display display(boolean haul, boolean banner, int rushWidth) {
            return new Display(haul ? haulNumber : null, haul ? haulNote : null, haul ? haulWord : null,
                banner ? bannerTitle : null, banner ? bannerText : null, rushWidth, rushWidth >= 0 ? energy : 0,
                slots, tutorialVisible);
        }

        boolean showStrokeWait(long now, long readyAt) {
            if (readyAt <= now || bannerUntil > now) return false;
            bannerTitle = "TOOL RECOVERING";
            bannerText = "Give it a moment before the next stroke.";
            bannerUntil = readyAt;
            return true;
        }

        void worked(Station station, int energyLeft, long now) {
            workedStation = station;
            energy = energyLeft;
            rushUntil = now + 6000;
        }

        int rushWidth(long now) {
            if (now >= rushUntil) workedStation = null;
            if (workedStation == null) return -1;
            synchronized (workedStation) {
                return (int) Math.round(RUSH_BAR * Math.clamp(workedStation.progress().rush, 0, 1));
            }
        }
    }

    record Slot(String name, String state, int width, boolean full) {
        static Slot fromFill(String name, String state, double fill, boolean full) {
            int width = full && fill < 0.05 ? BAR : (int) Math.round(BAR * fill);
            return new Slot(name, state, width, full);
        }
    }

    private ProductionHud(PlayerRef player) { super(player, ID, 0); }

    @Override
    protected void build(@Nonnull UICommandBuilder commands) { commands.append("EterniaMod/ProductionHud.ui"); }

    static View view(UUID player) { return VIEWS.computeIfAbsent(player, id -> new View()); }

    static void forget(UUID player) { VIEWS.remove(player); }

    static void departed(RemovedPlayerFromWorldEvent event) {
        var holder = event.getHolder();
        PlayerRef player = holder.getComponent(PlayerRef.getComponentType());
        if (player == null) return;
        forget(player.getUuid());
        Player component = holder.getComponent(Player.getComponentType());
        if (component != null) component.getHudManager().removeCustomHud(player, ID);
    }

    static void haul(PlayerRef player, String number, String note, String word, double seconds) {
        View v = view(player.getUuid());
        v.haulNumber = number; v.haulNote = note; v.haulWord = word;
        v.haulUntil = System.currentTimeMillis() + (long) (seconds * 1000);
        push(player);
    }

    static void banner(PlayerRef player, String title, String text, double seconds) {
        View v = view(player.getUuid());
        v.bannerTitle = title; v.bannerText = text;
        v.bannerUntil = System.currentTimeMillis() + (long) (seconds * 1000);
        push(player);
    }

    static void waitForStroke(PlayerRef player, long readyAt) {
        if (view(player.getUuid()).showStrokeWait(System.currentTimeMillis(), readyAt)) push(player);
    }

    static void handWork(PlayerRef player, Station station, int energy, String number, String note) {
        view(player.getUuid()).worked(station, energy, System.currentTimeMillis());
        haul(player, number, note, "", 1.2);
    }

    /** Every refresh: the tracker for players standing on a plot whose stations they look after, and expiry of the rest. */
    static void refresh(ProductionRuntime runtime, World world) {
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, runtime.plugin);
        for (PlayerRef player : world.getPlayerRefs()) {
            var ref = player.getReference();
            if (ref == null || !ref.isValid()) continue;
            var preference = StationTrackerPreference.current(ref, ref.getStore());
            if (preference == StationTrackerPreference.Mode.OFF) {
                view(player.getUuid()).slots = List.of();
                push(player);
                continue;
            }
            var position = player.getTransform().getPosition();
            var plot = manager.plotAtColumn((int) Math.floor(position.x), (int) Math.floor(position.z));
            var slots = new ArrayList<Slot>();
            if (plot != null) for (Station s : runtime.stationsOf(plot.getPlotId())) {
                if (slots.size() >= SLOTS) break;
                if (!Owner.player(player.getUuid()).key().equals(s.row.owner)) {
                    var owner = HousingAccess.owner(plot);
                    if (owner == null || !runtime.hudAccess.visible(
                        new StationHudAccess.Visitor(owner, plot.getPlotId(), player.getUuid()))) continue;
                }
                Profession p = runtime.profession(s);
                synchronized (s) {
                    if (!preference.shows(s.row.progress.full)) continue;
                    var mods = runtime.mods(s);
                    double cap = ProductionMath.cap(runtime.rules, p, s.row.progress, mods);
                    double fill = cap <= 0 ? 0 : Math.clamp(s.row.progress.stockpile / cap, 0, 1);
                    boolean full = s.row.progress.full;
                    String state = s.golden > 0 ? "Golden moment" : full ? "Full" : s.row.progress.veinLeft > 0 && !p.harvest() ? "Vein struck"
                        : p.harvest() && ProductionMath.harvestIn(runtime.rules, s.row.progress, mods) <= 1 ? "Harvest Day next"
                        : (int) Math.floor(fill * 100) + "%";
                    slots.add(Slot.fromFill(p.station(), state, fill, full || s.golden > 0));
                }
            }
            View v = view(player.getUuid());
            v.slots = List.copyOf(slots);
            push(player);
        }
    }

    private static void push(PlayerRef player) {
        var ref = player.getReference();
        if (ref == null || !ref.isValid()) return;
        Player component = ref.getStore().getComponent(ref, Player.getComponentType());
        if (component == null) return;
        View v = view(player.getUuid());
        long now = System.currentTimeMillis();
        int rushWidth = v.rushWidth(now);
        boolean haul = v.haulUntil > now, banner = v.bannerUntil > now;
        var huds = component.getHudManager();
        ProductionHud hud = huds.getCustomHud(ID) instanceof ProductionHud existing ? existing : null;
        if (!haul && !banner && rushWidth < 0 && v.slots.isEmpty()) {
            if (hud != null) { huds.removeCustomHud(player, ID); }
            return;
        }
        if (hud == null) { hud = new ProductionHud(player); huds.addCustomHud(player, hud); }
        v.tutorialVisible = com.hexvane.eterniamod.tutorial.TutorialRuntime.hudVisible(component);
        Display signature = v.display(haul, banner, rushWidth);
        if (signature.equals(hud.sent)) return;
        hud.sent = signature;
        hud.update(false, commands(v, haul, banner, rushWidth));
    }

    /** Package private for the render check. */
    static UICommandBuilder commands(View v, boolean haul, boolean banner, int rushWidth) {
        var c = new UICommandBuilder();
        // Leave a 12 pixel gap beside the 330 pixel tutorial panel and keep all six rows at the top.
        var tracker = UiAnchors.size(240, 300);
        tracker.setTop(com.hypixel.hytale.server.core.ui.Value.of(64));
        tracker.setRight(com.hypixel.hytale.server.core.ui.Value.of(v.tutorialVisible ? 366 : 24));
        c.setObject("#ProdTracker.Anchor", tracker);
        c.set("#ProdHaul.Visible", haul);
        if (haul) {
            c.set("#HaulNumber.TextSpans", Message.raw(v.haulNumber));
            c.set("#HaulNote.TextSpans", Message.raw(v.haulNote));
            c.set("#HaulWord.TextSpans", Message.raw(v.haulWord));
        }
        c.set("#ProdBanner.Visible", banner);
        if (banner) {
            c.set("#BannerTitle.TextSpans", Message.raw(v.bannerTitle));
            c.set("#BannerText.TextSpans", Message.raw(v.bannerText));
        }
        c.set("#ProdRush.Visible", rushWidth >= 0);
        if (rushWidth >= 0) {
            c.set("#RushEnergy.TextSpans", Message.raw("Presses left today: " + v.energy + " / " + ProductionRules.DEFAULT.dailyEnergy()));
            c.setObject("#RushFill.Anchor", UiAnchors.size(rushWidth, 8));
        }
        for (int i = 0; i < SLOTS; i++) {
            String slot = "#Slot" + i;
            boolean on = i < v.slots.size();
            c.set(slot + ".Visible", on);
            if (!on) continue;
            Slot s = v.slots.get(i);
            c.set(slot + " #Name.TextSpans", Message.raw(s.name()));
            c.set(slot + " #State.TextSpans", Message.raw(s.state()).color(s.full() ? "#d8b66b" : "#b5c3b8"));
            c.setObject(slot + " #Fill.Anchor", UiAnchors.size(s.full() ? 0 : s.width(), 6));
            c.setObject(slot + " #FillFull.Anchor", UiAnchors.size(s.full() ? s.width() : 0, 6));
        }
        return c;
    }
}
