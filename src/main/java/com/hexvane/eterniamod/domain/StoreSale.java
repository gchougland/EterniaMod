package com.hexvane.eterniamod.domain;

import java.util.UUID;

/**
 * Something just bought, told once its purchase is saved for good ({@link EterniaServices#onStoreSale}).
 *
 * @param id      the purchase's own id, the same however often it is asked about
 * @param website bought with money on the website, rather than with Crowns in the Crown Store
 * @param player  null when it went to a guild
 * @param crowns  what it cost in Crowns; 0 on the website, which never tells the game a price
 * @param renewal another period of a subscription the player already had
 */
public record StoreSale(String id, boolean website, UUID player, String item, long quantity, long crowns, boolean renewal) {}
