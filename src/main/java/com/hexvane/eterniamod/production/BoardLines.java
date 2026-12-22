package com.hexvane.eterniamod.production;

import java.util.List;

/** Which lines of a production board a player sees. Plain logic, kept apart from the page so it can be tested. */
final class BoardLines {
    static final int SHOWN = 8;

    private BoardLines() {}

    /** The lines to show: the top {@link #SHOWN}, or the top ones and the viewer's own line when they are further down. */
    record Line(int place, ProductionRuntime.Standing standing, boolean you) {}

    static List<Line> lines(List<ProductionRuntime.Standing> board, String viewer) {
        var out = new java.util.ArrayList<Line>();
        int you = -1;
        for (int i = 0; i < board.size(); i++) if (board.get(i).owner().equals(viewer)) { you = i; break; }
        int top = you >= SHOWN ? SHOWN - 1 : SHOWN;
        int place = 0;
        double previous = -1;
        for (int i = 0; i < board.size(); i++) {
            var standing = board.get(i);
            if (standing.goods() != previous) place = i + 1;
            previous = standing.goods();
            if (i < top || i == you) out.add(new Line(place, standing, i == you));
            if (i >= top && i >= you) break;
        }
        return out;
    }
}
