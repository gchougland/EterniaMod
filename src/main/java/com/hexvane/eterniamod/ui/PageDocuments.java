package com.hexvane.eterniamod.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads the shape of the mod's own screen documents: which elements exist, their ids, their order and the plain
 * values they start with. Styles and layout are not read. A template from the game's own files stays opaque.
 */
final class PageDocuments {
    private static final String ROOT = "/Common/UI/Custom/";
    private static final ConcurrentHashMap<String, Optional<Document>> CACHE = new ConcurrentHashMap<>();

    private PageDocuments() {}

    /** One written element. The kind is an element type, a template reference, or empty for an override by id. */
    static final class Element {
        final String kind;
        final String id;
        final Map<String, String> values = new HashMap<>();
        final List<Element> children = new ArrayList<>();

        Element(String kind, String id) { this.kind = kind; this.id = id; }
    }

    static final class Document {
        final String folder;
        final Element body = new Element("", "");
        final Map<String, String> imports = new HashMap<>();
        final Map<String, Element> templates = new LinkedHashMap<>();

        Document(String folder) { this.folder = folder; }
    }

    /** New nodes for a document's top elements, or null when the document is not one of ours or cannot be read. */
    static List<PageTree.Node> create(String path) {
        var document = CACHE.computeIfAbsent(path, PageDocuments::load).orElse(null);
        return document == null ? null : create(document);
    }

    static List<PageTree.Node> createInline(String source) {
        try { return create(parse(source, "")); }
        catch (IllegalArgumentException unreadable) { return null; }
    }

    private static List<PageTree.Node> create(Document document) {
        var nodes = new ArrayList<PageTree.Node>();
        for (var element : document.body.children) nodes.add(create(element, document, 0));
        return nodes;
    }

    private static PageTree.Node create(Element element, Document document, int depth) {
        PageTree.Node node;
        int mark = element.kind.indexOf('@');
        if (mark < 0) node = new PageTree.Node(element.id);
        else {
            var home = document;
            if (mark > 0) {
                String file = document.imports.get(element.kind.substring(0, mark - 1));
                home = file == null ? null : CACHE.computeIfAbsent(resolve(document.folder, file), PageDocuments::load).orElse(null);
            }
            var template = home == null ? null : home.templates.get(element.kind.substring(mark));
            if (template == null || depth > 20) {
                node = new PageTree.Node(element.id);
                node.opaque = true;
            } else {
                node = create(template, home, depth + 1);
                if (!element.id.isEmpty()) node.id = element.id;
            }
        }
        fill(node, element, document, depth);
        return node;
    }

    private static void fill(PageTree.Node node, Element element, Document document, int depth) {
        node.initial.putAll(element.values);
        for (var child : element.children) {
            if (!child.kind.isEmpty()) { node.children.add(create(child, document, depth)); continue; }
            var existing = node.find(child.id);
            if (existing == null) {
                existing = new PageTree.Node(child.id);
                existing.opaque = node.opaque;
                node.children.add(existing);
            }
            fill(existing, child, document, depth);
        }
    }

    private static Optional<Document> load(String path) {
        try (var stream = PageDocuments.class.getResourceAsStream(ROOT + path)) {
            if (stream == null) return Optional.empty();
            return Optional.of(parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8), folder(path)));
        } catch (IOException | IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    private static String folder(String path) { return path.substring(0, path.lastIndexOf('/') + 1); }

    private static String resolve(String folder, String file) {
        var parts = new ArrayList<String>();
        for (String part : (folder + file).split("/")) {
            if (part.equals("..")) { if (!parts.isEmpty()) parts.removeLast(); }
            else if (!part.isEmpty() && !part.equals(".")) parts.add(part);
        }
        return String.join("/", parts);
    }

    static Document parse(String source, String folder) {
        var document = new Document(folder);
        new Parser(source, document).body(document.body, true);
        return document;
    }

    private static final class Parser {
        private final String text;
        private final Document document;
        private int at;

        Parser(String text, Document document) { this.text = text.startsWith("\uFEFF") ? text.substring(1) : text; this.document = document; }

        void body(Element owner, boolean top) {
            while (true) {
                var head = new StringBuilder();
                char end = head(head);
                String words = head.toString().strip();
                if (end == '\0' || end == '}') {
                    if (!words.isEmpty() || top != (end == '\0')) throw new IllegalArgumentException("Unfinished block");
                    return;
                }
                if (end == ';') { value(owner, words, top); continue; }
                int equals = words.indexOf('=');
                String name = equals < 0 ? "" : words.substring(0, equals).strip();
                String header = words.substring(equals + 1).strip();
                int hash = header.indexOf('#');
                var element = new Element((hash < 0 ? header : header.substring(0, hash)).strip(),
                    hash < 0 ? "" : header.substring(hash + 1).strip());
                body(element, false);
                if (equals < 0) owner.children.add(element); else document.templates.put(name, element);
            }
        }

        private void value(Element owner, String words, boolean top) {
            if (words.isEmpty()) return;
            int equals = words.indexOf('='), colon = words.indexOf(':');
            if (words.charAt(0) == '$' && equals > 0) {
                String file = words.substring(equals + 1).strip();
                if (file.length() > 1 && file.charAt(0) == '"') document.imports.put(words.substring(0, equals).strip(), file.substring(1, file.length() - 1));
            } else if (words.charAt(0) == '@' && equals > 0) {
                if (!top) owner.values.put(words.substring(0, equals).strip(), words.substring(equals + 1).strip());
            } else if (colon > 0) owner.values.put(words.substring(0, colon).strip(), words.substring(colon + 1).strip());
        }

        /** Reads to the next brace or semicolon outside brackets and strings. */
        private char head(StringBuilder into) {
            int depth = 0;
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '/' && at < text.length() && text.charAt(at) == '/') {
                    while (at < text.length() && text.charAt(at) != '\n') at++;
                    continue;
                }
                if (c == '/' && at < text.length() && text.charAt(at) == '*') {
                    int close = text.indexOf("*/", at);
                    at = close < 0 ? text.length() : close + 2;
                    continue;
                }
                if (c == '"') {
                    into.append(c);
                    while (at < text.length()) {
                        c = text.charAt(at++);
                        into.append(c);
                        if (c == '\\' && at < text.length()) into.append(text.charAt(at++));
                        else if (c == '"') break;
                    }
                    continue;
                }
                if (c == '(' || c == '[') depth++;
                if (c == ')' || c == ']') depth--;
                if (depth == 0 && (c == '{' || c == '}' || c == ';')) return c;
                into.append(c);
            }
            return '\0';
        }
    }
}
