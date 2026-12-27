package com.hexvane.eterniamod.ui;

import com.hypixel.hytale.protocol.packets.interface_.CustomUICommand;
import com.hypixel.hytale.protocol.packets.interface_.CustomUICommandType;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBinding;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.BsonDocument;

/**
 * The server's copy of what a player's screen holds. Redrawing a page from nothing throws its elements away and every
 * scroll bar jumps to the top, so {@link #update} works out the few changes that turn the open screen into the new
 * one. Each answer is tried on this copy first. Anything it cannot follow gives no answer, and the page is redrawn.
 */
final class PageTree {
    /** The key of a click that no longer means anything. */
    static final String UNBOUND = "EterniaUnbound";
    /** Values only the server changes, so one that is already on the screen need not be sent again. */
    private static final Set<String> SERVER_ONLY = Set.of("Text", "TextSpans", "Visible", "Disabled", "Anchor", "ItemId",
        "AssetPath", "Background", "TooltipText");

    record Update(CustomUICommand[] commands, CustomUIEventBinding[] bindings) {}
    private record Value(CustomUICommand command, int order) {}
    private record Bound(CustomUIEventBinding binding, int order) {}

    static final class Node {
        String id;
        /** Holds elements from the game's own templates that cannot be listed here. */
        boolean opaque;
        boolean cleared;
        /** Its scroll bars start over, so the element on the screen is replaced by a new one. */
        boolean fresh;
        /** The document or markup this was appended from, or null for a fixed part of its document. */
        String origin;
        /** The selector the page uses for this list. */
        String address;
        final Map<String, String> initial = new HashMap<>();
        final List<Node> children = new ArrayList<>();
        /** Elements inside a game template, known only because the page addressed them. */
        final Map<String, Node> hidden = new LinkedHashMap<>();
        private final Map<String, Value> values = new LinkedHashMap<>();
        private final Map<Object, Bound> bindings = new LinkedHashMap<>();

        Node(String id) { this.id = id; }

        Node find(String wanted) {
            for (var child : children) {
                if (child.id.equals(wanted)) return child;
                var found = child.find(wanted);
                if (found != null) return found;
            }
            return null;
        }

        private boolean hides() {
            var set = values.get("Visible");
            return set == null ? "false".equals(initial.get("Visible")) : set.command.data.contains("false");
        }
        private boolean holdsOpaque() {
            if (opaque) return true;
            for (var child : children) if (child.holdsOpaque()) return true;
            return false;
        }
        private int fixed() {
            int count = 0;
            for (var child : children) if (child.origin == null) count++;
            return count;
        }
    }

    private final Node root = new Node("");
    private boolean lost;
    /** Why the page had to be redrawn, for the log. */
    String reason = "";
    private List<String> startAtTop = List.of();
    private int order;

    static PageTree of(CustomUICommand[] commands, CustomUIEventBinding[] bindings) {
        var tree = new PageTree();
        tree.apply(commands, bindings);
        return tree;
    }

    /** False once something was sent that this copy could not follow. */
    boolean follows() { return !lost; }

    /** Areas whose scroll bar goes back to the top. The game forgets the position of anything it hides. */
    void startAtTop(List<String> selectors) { startAtTop = List.copyOf(selectors); }

    /** Puts new elements on the screen for everything the page added to this area, and leaves the rest alone. */
    void replace(String selector) {
        var area = resolve(selector);
        if (area != null) for (var child : area.children) if (child.origin != null) child.fresh = true;
    }

    void apply(CustomUICommand[] commands, CustomUIEventBinding[] bindings) {
        for (var command : commands) if (!lost && !apply(command)) { lost = true; reason = command.type + " " + command.selector; }
        for (var binding : bindings) {
            if (lost) return;
            var node = resolve(binding.selector);
            if (node == null) { lost = true; reason = "Bind " + binding.selector; } else node.bindings.put(binding.type, new Bound(binding, order++));
        }
    }

    private boolean apply(CustomUICommand command) {
        String selector = command.selector;
        if (command.type == CustomUICommandType.Set) {
            int dot = selector.indexOf('.');
            var node = dot < 0 ? null : resolve(selector.substring(0, dot));
            if (node == null) return false;
            String property = selector.substring(dot + 1);
            node.values.remove(property);
            node.values.put(property, new Value(command, order++));
            return true;
        }
        if (command.type == CustomUICommandType.Append || command.type == CustomUICommandType.AppendInline) {
            var node = selector == null ? root : resolve(selector);
            var added = node == null ? null : make(command);
            if (added == null || node != root && added.size() != 1 || node.opaque && !node.cleared) return false;
            node.children.addAll(added);
            node.address = selector;
            return true;
        }
        var node = resolve(selector);
        if (node == null) return false;
        if (command.type == CustomUICommandType.Clear) {
            node.children.clear();
            node.hidden.clear();
            node.cleared = true;
            node.address = selector;
            return true;
        }
        var parent = parentOf(root, node);
        if (parent == null) return false;
        int index = parent.children.indexOf(node);
        if (command.type == CustomUICommandType.Remove) {
            if (node.origin == null) return false;
            parent.children.remove(index);
            return true;
        }
        var added = make(command);
        if (added == null || added.size() != 1 || node.origin == null) return false;
        parent.children.add(index, added.getFirst());
        return true;
    }

    private static boolean inline(CustomUICommandType type) {
        return type == CustomUICommandType.AppendInline || type == CustomUICommandType.InsertBeforeInline;
    }

    private static List<Node> make(CustomUICommand command) {
        boolean inline = inline(command.type);
        var nodes = inline ? PageDocuments.createInline(command.text) : PageDocuments.create(command.text);
        if (nodes != null) for (var node : nodes) node.origin = (inline ? "=" : "") + command.text;
        return nodes;
    }

    private static Node parentOf(Node from, Node wanted) {
        for (var child : from.children) {
            if (child == wanted) return from;
            var found = parentOf(child, wanted);
            if (found != null) return found;
        }
        return null;
    }

    /** Finds an element the way the game does: each id is the first match in document order, then an index per bracket. */
    private Node resolve(String selector) {
        if (selector == null) return null;
        var scope = root;
        for (String step : selector.split(" ")) {
            if (!step.startsWith("#")) return null;
            String[] parts = step.substring(1).split("\\[");
            var node = scope.find(parts[0]);
            if (node == null) node = scope.hidden.get(parts[0]);
            if (node == null) {
                if (scope == root || !scope.holdsOpaque()) return null;
                node = new Node(parts[0]);
                node.opaque = true;
                scope.hidden.put(parts[0], node);
            }
            for (int i = 1; i < parts.length; i++) {
                if (node.opaque && !node.cleared || !parts[i].endsWith("]")) return null;
                int index;
                try { index = Integer.parseInt(parts[i].substring(0, parts[i].length() - 1)); }
                catch (NumberFormatException malformed) { return null; }
                if (index < 0 || index >= node.children.size()) return null;
                node = node.children.get(index);
            }
            scope = node;
        }
        return scope;
    }

    /**
     * What to send so the open screen, which this copy describes, becomes the wanted one. Afterwards this copy
     * describes the wanted screen. Null when it cannot be done in place; this copy is then no longer usable.
     */
    Update update(PageTree wanted) {
        if (lost || wanted.lost) { if (!lost) reason = wanted.reason; return null; }
        var plan = new Plan();
        if (!plan.match(root, wanted.root, false)) { lost = true; reason = plan.reason; return null; }
        var commands = new ArrayList<>(plan.structure);
        var hidden = new HashSet<Node>();
        for (var command : plan.structure) if (!apply(command)) { lost = true; return null; }
        for (var reset : plan.resets) {
            int dot = reset.selector.indexOf('.');
            var node = resolve(reset.selector.substring(0, dot));
            if (node == null) { lost = true; return null; }
            node.values.remove(reset.selector.substring(dot + 1));
            commands.add(reset);
        }
        var bindings = new ArrayList<CustomUIEventBinding>();
        for (var selector : plan.unbound) {
            var node = resolve(selector.selector);
            if (node == null) { lost = true; return null; }
            node.bindings.remove(selector.type);
            bindings.add(new CustomUIEventBinding(selector.type, selector.selector, "{\"" + UNBOUND + "\": \"1\"}", false));
        }
        for (String selector : wanted.startAtTop) {
            var node = resolve(selector);
            if (node == null) { lost = true; return null; }
            // Shown again below when the page sets this itself, and here when it does not.
            hidden.add(node);
            commands.addAll(Arrays.asList(new UICommandBuilder().set(selector + ".Visible", false).getCommands()));
            if (!wanted.resolve(selector).values.containsKey("Visible"))
                commands.addAll(Arrays.asList(new UICommandBuilder().set(selector + ".Visible", true).getCommands()));
        }
        for (var value : wanted.inOrder(node -> node.values.values(), Value::order)) {
            var command = value.command;
            int dot = command.selector.indexOf('.');
            var node = resolve(command.selector.substring(0, dot));
            if (node == null) { lost = true; return null; }
            String property = command.selector.substring(dot + 1);
            var shown = node.values.get(property);
            boolean words = property.equals("Text") || property.equals("TextSpans");
            boolean same = shown != null && Objects.equals(shown.command.data, command.data) && SERVER_ONLY.contains(property)
                && !(words && node.values.containsKey("Text") && node.values.containsKey("TextSpans"));
            if (!same || property.equals("Visible") && hidden.contains(node)) commands.add(command);
            node.values.remove(property);
            node.values.put(property, new Value(command, order++));
        }
        commands.addAll(plan.last);
        for (var bound : wanted.inOrder(node -> node.bindings.values(), Bound::order)) {
            var binding = bound.binding;
            var node = resolve(binding.selector);
            if (node == null) { lost = true; return null; }
            var shown = node.bindings.put(binding.type, new Bound(binding, order++));
            if (shown == null || !sameBinding(shown.binding, binding)) bindings.add(binding);
        }
        if (!same(root, wanted.root)) { lost = true; reason = "The result differs"; return null; }
        return new Update(commands.toArray(CustomUICommand[]::new), bindings.toArray(CustomUIEventBinding[]::new));
    }

    private static boolean sameBinding(CustomUIEventBinding a, CustomUIEventBinding b) {
        return a.type == b.type && a.locksInterface == b.locksInterface && Objects.equals(a.data, b.data);
    }

    private <T> List<T> inOrder(java.util.function.Function<Node, java.util.Collection<T>> of, java.util.function.ToIntFunction<T> order) {
        var all = new ArrayList<T>();
        collect(root, of, all);
        all.sort(Comparator.comparingInt(order));
        return all;
    }
    private static <T> void collect(Node node, java.util.function.Function<Node, java.util.Collection<T>> of, List<T> into) {
        into.addAll(of.apply(node));
        for (var child : node.children) collect(child, of, into);
        for (var child : node.hidden.values()) collect(child, of, into);
    }

    private static boolean same(Node a, Node b) {
        if (!a.id.equals(b.id) || !Objects.equals(a.origin, b.origin) || a.children.size() != b.children.size()
            || !a.values.keySet().equals(b.values.keySet()) || !a.bindings.keySet().equals(b.bindings.keySet())) return false;
        for (var entry : a.values.entrySet())
            if (!Objects.equals(entry.getValue().command.data, b.values.get(entry.getKey()).command.data)) return false;
        for (var entry : a.bindings.entrySet())
            if (!sameBinding(entry.getValue().binding, b.bindings.get(entry.getKey()).binding)) return false;
        for (int i = 0; i < a.children.size(); i++) if (!same(a.children.get(i), b.children.get(i))) return false;
        var names = new HashSet<>(a.hidden.keySet());
        names.addAll(b.hidden.keySet());
        var none = new Node("");
        for (String name : names) {
            var left = a.hidden.get(name);
            var right = b.hidden.get(name);
            if (left != null && right != null ? !same(left, right) : !bare(left != null ? left : right)) return false;
        }
        return true;
    }
    private static boolean bare(Node node) {
        return node.values.isEmpty() && node.bindings.isEmpty() && node.children.isEmpty()
            && node.hidden.values().stream().allMatch(PageTree::bare);
    }

    private static final class Plan {
        final List<CustomUICommand> structure = new ArrayList<>();
        final List<CustomUICommand> resets = new ArrayList<>();
        final List<CustomUICommand> last = new ArrayList<>();
        final List<CustomUIEventBinding> unbound = new ArrayList<>();
        String reason = "The documents differ";

        /** True when the element can stay on the screen and be changed into the wanted one. */
        boolean match(Node shown, Node wanted, boolean outOfSight) {
            boolean unseen = outOfSight || wanted.hides();
            for (var entry : shown.values.entrySet()) {
                String property = entry.getKey();
                if (wanted.values.containsKey(property)) continue;
                if (reset(shown, wanted, property, entry.getValue().command.selector)) continue;
                // An old picture on something that is not shown can stay until the page sets the next one.
                if (unseen) wanted.values.put(property, entry.getValue());
                else { reason = "No longer sets " + entry.getValue().command.selector; return false; }
            }
            for (var entry : shown.bindings.entrySet())
                if (!wanted.bindings.containsKey(entry.getKey())) unbound.add(entry.getValue().binding);
            for (var entry : shown.hidden.entrySet())
                if (!match(entry.getValue(), wanted.hidden.computeIfAbsent(entry.getKey(), Node::new), unseen)) return false;

            int fixed = shown.fixed();
            if (fixed != wanted.fixed()) return false;
            for (int i = 0; i < fixed; i++) {
                if (shown.children.get(i).origin != null || wanted.children.get(i).origin != null) return false;
                if (!match(shown.children.get(i), wanted.children.get(i), unseen)) return false;
            }
            String list = wanted.address != null ? wanted.address : shown.address;
            int have = shown.children.size(), want = wanted.children.size();
            if (list == null) {
                // The page itself: its documents were appended to nothing, so they can only be kept.
                if (have != want) return false;
                for (int i = fixed; i < have; i++)
                    if (!shown.children.get(i).origin.equals(wanted.children.get(i).origin)
                        || !match(shown.children.get(i), wanted.children.get(i), unseen)) return false;
                return true;
            }
            for (int i = have - 1; i >= Math.max(want, fixed); i--)
                structure.add(new CustomUICommand(CustomUICommandType.Remove, list + "[" + i + "]", null, null));
            for (int i = fixed; i < Math.min(have, want); i++) {
                var row = wanted.children.get(i);
                int[] mark = {structure.size(), resets.size(), last.size(), unbound.size()};
                if (!row.fresh && shown.children.get(i).origin.equals(row.origin) && match(shown.children.get(i), row, unseen)) continue;
                cut(structure, mark[0]); cut(resets, mark[1]); cut(last, mark[2]); cut(unbound, mark[3]);
                structure.add(new CustomUICommand(row.origin.startsWith("=") ? CustomUICommandType.InsertBeforeInline
                    : CustomUICommandType.InsertBefore, list + "[" + i + "]", null, text(row)));
                structure.add(new CustomUICommand(CustomUICommandType.Remove, list + "[" + (i + 1) + "]", null, null));
                fill(row);
            }
            for (int i = Math.max(have, fixed); i < want; i++) append(list, wanted.children.get(i));
            return true;
        }

        private static void cut(List<?> list, int size) { list.subList(size, list.size()).clear(); }
        private static String text(Node row) { return row.origin.startsWith("=") ? row.origin.substring(1) : row.origin; }

        private void append(String list, Node row) {
            structure.add(new CustomUICommand(row.origin.startsWith("=") ? CustomUICommandType.AppendInline
                : CustomUICommandType.Append, list, null, text(row)));
            fill(row);
        }

        /** Everything the page adds inside an element that has just been put on the screen. */
        private void fill(Node node) {
            if (node.cleared) structure.add(new CustomUICommand(CustomUICommandType.Clear, node.address, null, null));
            for (var child : node.children) if (child.origin == null) fill(child); else append(node.address, child);
            for (var child : node.hidden.values()) fill(child);
        }

        /** Puts a value the page no longer sets back to what the document says. */
        private boolean reset(Node shown, Node wanted, String property, String selector) {
            var out = new UICommandBuilder();
            switch (property) {
                case "Visible", "Disabled" -> {
                    String start = shown.initial.get(property);
                    if (start == null) start = property.equals("Visible") ? "true" : "false";
                    if (!start.equals("true") && !start.equals("false")) return false;
                    out.set(selector, start.equals("true"));
                }
                case "Text" -> {
                    String start = words(shown);
                    if (start == null) return false;
                    out.set(selector, start);
                }
                case "TextSpans" -> {
                    var plain = wanted.values.get("Text");
                    String start = plain == null ? words(shown) : BsonDocument.parse(plain.command.data).get("0").asString().getValue();
                    if (start == null) return false;
                    out.set(selector, Message.raw(start));
                    if (plain != null) {
                        // The plain text goes out with the other values; the spans must not be left over it.
                        resets.add(out.getCommands()[0]);
                        last.add(out.getCommands()[0]);
                        return true;
                    }
                }
                default -> { return false; }
            }
            resets.addAll(Arrays.asList(out.getCommands()));
            return true;
        }

        private static String words(Node node) {
            String start = node.initial.get("Text");
            for (int hops = 0; start != null && start.startsWith("@") && hops < 5; hops++) start = node.initial.get(start);
            if (start == null) return node.opaque || node.initial.containsKey("Text") ? null : "";
            if (start.length() < 2 || start.charAt(0) != '"' || !start.endsWith("\"")) return null;
            return start.substring(1, start.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
    }
}
