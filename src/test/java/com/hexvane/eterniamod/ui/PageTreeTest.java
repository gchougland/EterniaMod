package com.hexvane.eterniamod.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.hypixel.hytale.protocol.packets.interface_.CustomUICommand;
import com.hypixel.hytale.protocol.packets.interface_.CustomUICommandType;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A change to an open page is sent as a change, so its scroll bars stay where the player left them. */
class PageTreeTest {
    /** The builders need the server's own log manager, so the checks run in their own process. */
    @Test void openPagesChangeInPlace(@TempDir Path temp) throws Exception {
        String cp = String.join(java.io.File.pathSeparator, location(getClass()), location(PageTree.class), "src/main/resources",
            location(UICommandBuilder.class), location(Test.class), location(org.opentest4j.AssertionFailedError.class),
            location(org.junit.platform.commons.JUnitException.class));
        String exe = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var log = temp.resolve("pages.log");
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", exe).toString(),
            "-Djava.util.logging.manager=com.hypixel.hytale.logger.backend.HytaleLogManager", "-cp", cp, Probe.class.getName())
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), Files.readString(log));
            System.out.print(Files.readString(log));
        } finally { if (child.isAlive()) child.destroyForcibly(); }
    }
    private static String location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }
    public static final class Probe {
        public static void main(String[] args) {
            int failed = 0, run = 0;
            for (var method : Cases.class.getDeclaredMethods()) {
                if (!method.getName().startsWith("check")) continue;
                run++;
                try { method.invoke(new Cases()); }
                catch (Throwable failure) { failed++; System.out.println(method.getName()); (failure.getCause() == null ? failure : failure.getCause()).printStackTrace(System.out); }
            }
            System.exit(failed == 0 && run == 14 ? 0 : 1);
        }
    }

    static final class Cases {
    private static PageTree tree(BiConsumer<UICommandBuilder, UIEventBuilder> page) {
        var c = new UICommandBuilder();
        var e = new UIEventBuilder();
        page.accept(c, e);
        var tree = PageTree.of(c.getCommands(), e.getEvents());
        assertTrue(tree.follows(), tree.reason);
        return tree;
    }
    private static PageTree.Update change(PageTree from, PageTree to) {
        var update = from.update(to);
        assertNotNull(update, from.reason);
        assertTrue(Arrays.stream(update.commands()).noneMatch(c -> c.type == CustomUICommandType.Clear));
        return update;
    }
    private static List<String> of(PageTree.Update update, CustomUICommandType type) {
        return Arrays.stream(update.commands()).filter(c -> c.type == type).map(c -> c.selector).toList();
    }

    /** A station's upgrade list: names, prices and buttons, the way the real page writes them. */
    private static PageTree station(String... rows) {
        return tree((c, e) -> {
            c.append("EterniaMod/ProductionStation.ui");
            c.set("#Total.TextSpans", Message.raw("5"));
            for (int i = 0; i < rows.length; i++) {
                String[] row = rows[i].split("/");
                c.append("#TabRows", "EterniaMod/ProductionRow.ui");
                String at = "#TabRows[" + i + "]";
                c.set(at + " #PRowTitle.TextSpans", Message.raw(row[0]));
                c.set(at + " #PRowAction.Visible", row.length > 1);
                if (row.length > 1) {
                    c.set(at + " #PRowAction.TextSpans", Message.raw(row[1]));
                    c.set(at + " #PRowAction.Disabled", row[1].equals("999"));
                    e.addEventBinding(CustomUIEventBindingType.Activating, at + " #PRowAction", new EventData().append("Action", "Tool:" + row[2]), false);
                }
            }
        });
    }

    void checkBuyingAnUpgradeOnlyChangesTheRowThatChanged() {
        var update = change(station("Pick rank 1/10/0", "Bag rank 1/20/1", "Album"), station("Pick rank 2/999/0", "Bag rank 1/20/1", "Album"));
        assertEquals(List.of("#TabRows[0] #PRowTitle.TextSpans", "#TabRows[0] #PRowAction.TextSpans", "#TabRows[0] #PRowAction.Disabled"),
            of(update, CustomUICommandType.Set));
        assertEquals(3, update.commands().length);
        assertEquals(0, update.bindings().length);
    }

    void checkRowsComeAndGoAtTheEndOfTheList() {
        var update = change(station("One/1/0", "Two/2/1"), station("One/1/0", "Two/2/1", "Three/3/2"));
        assertEquals(List.of("#TabRows"), of(update, CustomUICommandType.Append));
        assertEquals(1, update.bindings().length);
        update = change(station("One/1/0", "Two/2/1", "Three/3/2", "Four/4/3"), station("One/1/0", "Two/2/1"));
        assertEquals(List.of("#TabRows[3]", "#TabRows[2]"), of(update, CustomUICommandType.Remove));
    }

    void checkButtonsFollowTheirRow() {
        var update = change(station("One/1/0", "Two/2/1"), station("Two/2/1"));
        assertEquals(1, update.bindings().length);
        assertTrue(update.bindings()[0].data.contains("Tool:1"));
        // A row whose button went away must not keep answering the old click.
        update = change(station("One/1/0"), station("One"));
        assertEquals(1, update.bindings().length);
        assertTrue(update.bindings()[0].data.contains(PageTree.UNBOUND));
    }

    void checkRepeatedChangesKeepWorking() {
        var open = station("A/1/0", "B/2/1");
        for (String[] rows : new String[][] {{"A/2/0"}, {}, {"C/1/2", "D", "E/5/4"}, {"C", "D/1/1"}}) change(open, station(rows));
        var last = change(open, station("C", "D/1/1"));
        assertEquals(0, last.commands().length);
        assertEquals(0, last.bindings().length);
    }

    void checkADifferentRowReplacesOnlyItself() {
        BiConsumer<UICommandBuilder, Boolean> chip = (c, on) -> {
            c.append("EterniaMod/GuildBoardPage.ui");
            c.append("#PostList", "EterniaMod/GuildPostNav.ui");
            c.append("#PostList", on ? "EterniaMod/GuildChipOn.ui" : "EterniaMod/GuildChip.ui");
            c.append("#PostList", "EterniaMod/GuildPostNav.ui");
        };
        var update = change(tree((c, e) -> chip.accept(c, false)), tree((c, e) -> chip.accept(c, true)));
        assertEquals(List.of("#PostList[1]"), of(update, CustomUICommandType.InsertBefore));
        assertEquals(List.of("#PostList[2]"), of(update, CustomUICommandType.Remove));
    }

    void checkValuesThePageStopsSettingGoBackToTheDocument() {
        var update = change(
            tree((c, e) -> { c.append("EterniaMod/ServicesPage.ui"); c.append("#ServicesBody", "EterniaMod/ServicesCollection.ui"); c.set("#CollectionSearch.Visible", true); }),
            tree((c, e) -> { c.append("EterniaMod/ServicesPage.ui"); c.append("#ServicesBody", "EterniaMod/ServicesCollection.ui"); }));
        var reset = Arrays.stream(update.commands()).filter(c -> "#CollectionSearch.Visible".equals(c.selector)).findFirst().orElseThrow();
        assertTrue(reset.data.contains("false"));
        assertEquals(1, update.commands().length);
    }

    void checkAnAreaThatIsNeverHiddenIsNotHiddenOnTheWay() {
        BiConsumer<UICommandBuilder, UIEventBuilder> page = (c, e) -> {
            c.append("EterniaMod/GuildBoardPage.ui"); c.set("#Reader.Visible", false); c.set("#Reader.Visible", true);
        };
        assertEquals(0, change(tree(page), tree(page)).commands().length);
        var next = tree(page);
        next.startAtTop(List.of("#Reader"));
        assertEquals(List.of("#Reader.Visible", "#Reader.Visible"), of(change(tree(page), next), CustomUICommandType.Set));
    }

    void checkAHiddenPictureCanStay() {
        BiConsumer<UICommandBuilder, Boolean> shop = (c, details) -> {
            c.append("EterniaMod/PremiumShopPage.ui");
            c.set("#Catalog.Visible", !details); c.set("#ConfirmView.Visible", details);
            if (details) { c.set("#SelectedPreview.Visible", true); c.set("#SelectedPreview.AssetPath", "a.png"); }
        };
        var open = tree((c, e) -> shop.accept(c, true));
        assertEquals(3, change(open, tree((c, e) -> shop.accept(c, false))).commands().length);
        // Shown again without a picture of its own, the old one would be wrong.
        assertNull(open.update(tree((c, e) -> { c.append("EterniaMod/PremiumShopPage.ui"); c.set("#ConfirmView.Visible", true); c.set("#SelectedPreview.Visible", true); })));
    }

    void checkAListThatIsClearedAndFilledAgain() {
        BiConsumer<UICommandBuilder, Integer> board = (c, rows) -> {
            c.append("EterniaMod/GuildBoardPage.ui");
            c.append("#PostList", "EterniaMod/GuildPostNav.ui");
            c.clear("#PostList");
            for (int i = 0; i < rows; i++) c.append("#PostList", "EterniaMod/GuildPostNav.ui");
        };
        assertEquals(0, change(tree((c, e) -> board.accept(c, 3)), tree((c, e) -> board.accept(c, 3))).commands().length);
        assertEquals(List.of("#PostList"), of(change(tree((c, e) -> board.accept(c, 3)), tree((c, e) -> board.accept(c, 4))), CustomUICommandType.Append));
        // The same when only the list is refreshed while the page is open.
        var open = tree((c, e) -> board.accept(c, 3));
        var refill = new UICommandBuilder().clear("#PostList").append("#PostList", "EterniaMod/GuildPostNav.ui");
        open.apply(refill.getCommands(), new UIEventBuilder().getEvents());
        assertTrue(open.follows(), open.reason);
        assertEquals(0, change(open, tree((c, e) -> board.accept(c, 1))).commands().length);
    }

    void checkANewCategoryKeepsTheStripBesideTheList() {
        BiConsumer<UICommandBuilder, String> shop = (c, title) -> {
            c.append("EterniaMod/PremiumShopPage.ui").append("#CardList", "EterniaMod/PremiumCards.ui");
            c.set("#Notice.Text", title);
        };
        var open = tree((c, e) -> shop.accept(c, "Pets"));
        var next = tree((c, e) -> shop.accept(c, "Titles"));
        next.replace("#CardList");
        var change = change(open, next);
        assertEquals(List.of("#CardList[0]"), of(change, CustomUICommandType.InsertBefore));
        assertEquals(List.of("#CardList[1]"), of(change, CustomUICommandType.Remove));
        assertEquals(3, change.commands().length);
    }

    /** Drawn on the world thread after each press, so a long list has to stay well inside one tick. */
    void checkALongListIsQuick() {
        var rows = new String[200];
        for (int i = 0; i < rows.length; i++) rows[i] = "Upgrade " + i + "/" + i + "/" + i;
        long best = Long.MAX_VALUE;
        for (int round = 0; round < 60; round++) {
            var open = station(rows);
            rows[round] = "Bought/1/" + round;
            long start = System.nanoTime();
            change(open, station(rows));
            best = Math.min(best, System.nanoTime() - start);
        }
        System.out.println("200 rows: " + best / 1000 + " microseconds");
        assertTrue(best < 15_000_000, "200 rows took " + best / 1000 + " microseconds");
    }

    /** Worlds draw pages at the same time and share the documents. */
    void checkWorldsCanDrawTogether() {
        var expected = change(station("One/1/0"), station("Two/2/0")).commands().length;
        assertTrue(java.util.stream.IntStream.range(0, 400).parallel()
            .allMatch(i -> change(station("One/1/0"), station("Two/2/0")).commands().length == expected));
    }

    void checkWhatCannotBeFollowedIsRedrawn() {
        var unknown = PageTree.of(new UICommandBuilder().append("Pages/SomethingVanilla.ui").getCommands(), new UIEventBuilder().getEvents());
        assertFalse(unknown.follows());
        assertNull(station("A").update(unknown));
        var open = station("A");
        open.apply(new CustomUICommand[] {new UICommandBuilder().set("#NotThere.Text", "x").getCommands()[0]}, new UIEventBuilder().getEvents());
        assertNull(open.update(station("A")));
    }

    /** Every document must be readable, or the pages that use it go back to jumping to the top. */
    void checkEveryDocumentIsRead() throws Exception {
        var folder = Path.of("src/main/resources/Common/UI/Custom/EterniaMod");
        var ids = Pattern.compile("(?:[A-Za-z@.$]+ )?#([A-Za-z0-9]+) *\\{");
        try (var files = Files.walk(folder)) {
            for (var file : files.filter(f -> f.toString().endsWith(".ui")).toList()) {
                String name = "EterniaMod/" + folder.relativize(file).toString().replace('\\', '/');
                var nodes = PageDocuments.create(name);
                assertNotNull(nodes, name);
                if (nodes.isEmpty()) continue;
                var tree = PageTree.of(new UICommandBuilder().append(name).getCommands(), new UIEventBuilder().getEvents());
                String source = Files.readString(file).replaceAll("//[^\n]*", "");
                // Ids inside a template belong to the pages that use it.
                source = source.replaceAll("(?ms)^@\\w+ *= *\\S+ *\\{.*?^?\\};", "");
                var found = ids.matcher(source);
                while (found.find()) {
                    tree.apply(new UICommandBuilder().set("#" + found.group(1) + ".Visible", true).getCommands(), new UIEventBuilder().getEvents());
                    assertTrue(tree.follows(), name + " " + tree.reason);
                }
            }
        }
    }
    }
}
