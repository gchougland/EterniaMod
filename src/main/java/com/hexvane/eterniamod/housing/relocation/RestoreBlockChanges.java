package com.hexvane.eterniamod.housing.relocation;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bson.BsonArray;
import org.bson.BsonDocument;

/** Updates sparse terrain changes in the two already encoded destination images. */
final class RestoreBlockChanges {
    // Bound the number of searches through the encoded image on a world tick.
    private static final int MAX_CHANGES = 16;
    private record Change(int index, BsonDocument before, BsonDocument after) {}
    record Images(NativeSnapshotStore.EncodedSnapshot baseline, NativeSnapshotStore.EncodedSnapshot after) {}

    static Images update(BsonDocument previous, BsonDocument current, BsonDocument edits, Images saved) {
        if (previous == current) return saved;
        if (!previous.keySet().equals(current.keySet())) return null;
        for (var field : previous.entrySet())
            if (!field.getKey().equals("blocks") && !field.getValue().equals(current.get(field.getKey()))) return null;
        var oldBlocks = previous.getArray("blocks");
        var newBlocks = current.getArray("blocks");
        if (oldBlocks.size() != newBlocks.size()) return null;
        var changes = new ArrayList<Change>();
        for (int i = 0; i < oldBlocks.size(); i++) {
            var oldBlock = oldBlocks.get(i).asDocument();
            var newBlock = newBlocks.get(i).asDocument();
            if (oldBlock.equals(newBlock)) continue;
            // Plain native blocks can change type in place (for example, grass turning into dirt).
            if (changes.size() == MAX_CHANGES || oldBlock.size() != 4 || newBlock.size() != 4
                || !oldBlock.isString("name") || !newBlock.isString("name") || !samePosition(oldBlock, newBlock)) return null;
            changes.add(new Change(i, oldBlock, newBlock));
        }
        if (changes.isEmpty()) return saved;
        var baseline = replace(saved.baseline(), changes);
        if (baseline == null) return null;
        // A packed edit takes precedence even when it happens to match the old destination block.
        Set<List<Integer>> changedPositions = new HashSet<>();
        for (var change : changes) changedPositions.add(position(change.before()));
        for (var edit : edits.getArray("blocks")) changedPositions.remove(position(edit.asDocument()));
        var visible = changes.stream().filter(change -> changedPositions.contains(position(change.before()))).toList();
        var after = replace(saved.after(), visible);
        return after == null ? null : new Images(baseline, after);
    }

    private static boolean samePosition(BsonDocument a, BsonDocument b) {
        return a.getInt32("x").equals(b.getInt32("x")) && a.getInt32("y").equals(b.getInt32("y"))
            && a.getInt32("z").equals(b.getInt32("z"));
    }

    private static List<Integer> position(BsonDocument block) {
        return List.of(block.getInt32("x").getValue(), block.getInt32("y").getValue(), block.getInt32("z").getValue());
    }

    private static NativeSnapshotStore.EncodedSnapshot replace(NativeSnapshotStore.EncodedSnapshot saved, List<Change> changes) {
        if (changes.isEmpty()) return saved;
        var rows = saved.document().getArray("blocks");
        var blocks = new BsonArray(rows);
        var json = new String(saved.bytes(), StandardCharsets.UTF_8);
        var updated = new StringBuilder(json.length());
        int cursor = 0;
        for (var change : changes) {
            if (change.index() >= rows.size() || !rows.get(change.index()).equals(change.before())) return null;
            var original = rows.get(change.index()).asDocument().toJson();
            // Only replace a complete, unique serialized row. Ambiguous nested component data uses full encoding.
            int offset = json.indexOf(original);
            if (offset < cursor || json.indexOf(original, offset + original.length()) >= 0) return null;
            updated.append(json, cursor, offset).append(change.after().toJson());
            cursor = offset + original.length();
            blocks.set(change.index(), change.after());
        }
        updated.append(json, cursor, json.length());
        var document = new BsonDocument();
        document.putAll(saved.document());
        document.put("blocks", blocks);
        return new NativeSnapshotStore.EncodedSnapshot(document, updated.toString().getBytes(StandardCharsets.UTF_8));
    }
}
