package com.hexvane.eterniamod.socialui;

import java.util.ArrayList;
import java.util.List;

/**
 * Where each entry of a Journal list is drawn. Cards share a line and everything else has a line of its own. Naming a
 * line that was never added disconnects the player, so lines are counted here rather than worked out from the entry.
 */
final class ListSpots {
    /** {@code cards} is how many cards the line holds, 0 for an entry with its own line. */
    record Spot(int line, int column, int cards) {}

    private ListSpots() {}

    /** {@code used} lines are already in the list above the first entry. */
    static List<Spot> of(List<Boolean> card, int perLine, int used) {
        var spots = new ArrayList<Spot>(card.size());
        int line = used;
        for (int i = 0; i < card.size(); line++) {
            int cards = 0;
            while (cards < perLine && i + cards < card.size() && card.get(i + cards)) cards++;
            for (int column = 0; column < Math.max(1, cards); column++) spots.add(new Spot(line, column, cards));
            i += Math.max(1, cards);
        }
        return spots;
    }
}
