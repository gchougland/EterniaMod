package com.hexvane.eterniamod.ui;

import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Checks that every drawn state of a page can become every other without a redraw. */
public final class PageChanges {
    private PageChanges() {}

    /** The changes that would still redraw the page, each with its reason. */
    public static List<String> redrawn(Map<String, UICommandBuilder> states) {
        var out = new ArrayList<String>();
        var none = new UIEventBuilder().getEvents();
        for (var from : states.entrySet()) for (var to : states.entrySet()) {
            var open = PageTree.of(from.getValue().getCommands(), none);
            if (open.update(PageTree.of(to.getValue().getCommands(), none)) == null) out.add(from.getKey() + " to " + to.getKey() + ": " + open.reason);
        }
        return out;
    }
}
