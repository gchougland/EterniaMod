package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Every station, plot and owner field survives a save and a copy, so a new field cannot be forgotten in one place. */
class ProductionRowRoundTripTest {
    /** Fields that only matter while the server runs, and are rebuilt or run out on their own. */
    private static final Set<String> NOT_SAVED = Set.of("cycleSeconds", "rush", "frenzySeconds", "full", "live");

    @Test void everyStationFieldIsSavedAndCopied() throws Exception {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.owner = "PLAYER:" + UUID.randomUUID();
        row.plot = UUID.randomUUID();
        var p = row.progress;
        int n = 1;
        for (Field f : fields(StationProgress.class)) n = fill(p, f, n);
        p.profession = "miner";
        p.queuedLevels = 1;
        p.dailyPresses = 3;
        var loaded = ProductionStore.station(row(row.id.toString(), ProductionStore.fields(row))).progress;
        var copied = p.copy();
        for (Field f : fields(StationProgress.class)) {
            assertEquals(describe(f.get(p)), describe(f.get(copied)), "copy() misses " + f.getName());
            if (!NOT_SAVED.contains(f.getName()))
                assertEquals(describe(f.get(p)), describe(f.get(loaded)), "the store misses " + f.getName());
        }
    }

    @Test void plotSpyFieldsAreSaved() {
        var row = new ProductionStore.PlotRow();
        row.id = UUID.randomUUID();
        row.plot.spyBoosts.add(123L);
        row.plot.spyBoosts.add(456L);
        var target = UUID.randomUUID();
        row.plot.spied.put(target, 20_001L);
        row.plot.spiesDay = 20_002;
        row.plot.spiesToday = 2;
        var loaded = ProductionStore.plot(row(row.id.toString(), ProductionStore.fields(row))).plot;
        assertEquals(row.plot.spyBoosts, loaded.spyBoosts);
        assertEquals(row.plot.spied, loaded.spied);
        assertEquals(20_002, loaded.spiesDay);
        assertEquals(2, loaded.spiesToday);
    }

    @Test void ownerRowsAreSaved() {
        var o = new ProductionStore.OwnerRow();
        o.key = "GUILD:" + UUID.randomUUID();
        o.lastVisitAt = 1; o.vacationUntil = 2; o.vacationCooldownUntil = 3;
        var loaded = ProductionStore.owner(row(o.key, ProductionStore.fields(o)));
        assertEquals(o.key, loaded.key);
        assertEquals(1, loaded.lastVisitAt);
        assertEquals(2, loaded.vacationUntil);
        assertEquals(3, loaded.vacationCooldownUntil);
    }

    private static java.util.List<Field> fields(Class<?> type) {
        var out = new java.util.ArrayList<Field>();
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            out.add(f);
        }
        return out;
    }

    /** Gives a field a distinct value that is not its default. Returns the next counter. */
    @SuppressWarnings("unchecked")
    private static int fill(Object o, Field f, int n) throws Exception {
        Class<?> t = f.getType();
        if (t == int.class) f.setInt(o, n);
        else if (t == long.class) f.setLong(o, 1000L + n);
        else if (t == double.class) f.setDouble(o, n + 0.5);
        else if (t == boolean.class) f.setBoolean(o, true);
        else if (t == String.class) f.set(o, "v" + n);
        else if (t == int[].class) { int[] a = (int[]) f.get(o); for (int i = 0; i < a.length; i++) a[i] = n + i; }
        else if (t == double[].class) { double[] a = (double[]) f.get(o); for (int i = 0; i < a.length; i++) a[i] = n + i + 0.25; }
        else if (Collection.class.isAssignableFrom(t)) { ((Collection<String>) f.get(o)).add("x" + n); ((Collection<String>) f.get(o)).add("y" + n); }
        else throw new AssertionError("Teach this test about " + f.getName() + " (" + t + ")");
        return n + 1;
    }

    private static String describe(Object v) {
        if (v instanceof int[] a) return java.util.Arrays.toString(a);
        if (v instanceof double[] a) return java.util.Arrays.toString(a);
        if (v instanceof Collection<?> c) return java.util.List.copyOf(c).toString();
        return String.valueOf(v);
    }

    private static TransactionalStore.Row row(String key, Map<String, String> fields) {
        return new TransactionalStore.Row("test", key, 1, fields);
    }
}
