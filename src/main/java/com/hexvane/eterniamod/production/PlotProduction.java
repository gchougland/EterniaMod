package com.hexvane.eterniamod.production;

import java.util.ArrayList;
import java.util.List;

/** Shared plot roles, collection streak and daily orders. */
public final class PlotProduction {
    public int streak;
    /** Day number (days since 1970, server time) of the last collect, 0 for never. */
    public long lastCollectDay;
    public long ordersDay;
    public final List<Order> orders = new ArrayList<>();
    public int goldenCaught;
    /** Hexagon roles in {@link PlotRoles#text()} form, empty until the plot is first looked at. */
    public String roles = "";
    /** End times (epoch ms) of this plot's spy boosts. Ended ones are dropped when the plot is next banked. */
    public final List<Long> spyBoosts = new ArrayList<>();
    /** Players this plot has spied on, with the day of the last visit, for the once a week rule. */
    public final java.util.Map<java.util.UUID, Long> spied = new java.util.HashMap<>();
    public long spiesDay;
    public int spiesToday;

    /** One of today's jobs. {@code kind} is collect, golden, levels or hand. */
    public static final class Order {
        public String kind;
        public double goal;
        public double done;

        public Order() {}

        public Order(String kind, double goal) { this.kind = kind; this.goal = goal; }

        public boolean complete() { return done >= goal; }
    }

    /** Counts a collect on {@code day}. Returns true when it is the plot's first collect of that day. */
    public boolean countCollect(long day) {
        if (day == lastCollectDay) return false;
        long missed = lastCollectDay == 0 ? 0 : day - lastCollectDay - 1;
        streak = Math.max(0, streak - 2 * (int) Math.clamp(missed, 0, 1000)) + 1;
        lastCollectDay = day;
        return true;
    }

    /** Deals today's three orders if the day changed. {@code perMinute} is the plot's best station, to size the goal. */
    public void dealOrders(long day, double perMinute) {
        if (day == ordersDay && !orders.isEmpty()) return;
        ordersDay = day;
        orders.clear();
        orders.add(new Order("collect", Math.max(50, Math.ceil(perMinute * 20))));
        orders.add(new Order("golden", 2));
        orders.add(new Order(day % 2 == 0 ? "levels" : "hand", day % 2 == 0 ? 10 : ProductionRules.DEFAULT.dailyEnergy()));
    }

    /** Adds progress to every unfinished order of {@code kind}. Returns the number newly completed. */
    public int progress(String kind, double amount) {
        int completed = 0;
        for (Order order : orders) {
            if (!order.kind.equals(kind) || order.complete()) continue;
            order.done = Math.min(order.goal, order.done + amount);
            if (order.complete()) completed++;
        }
        return completed;
    }

    public static String orderText(Order order, String unit) {
        return switch (order.kind) {
            case "collect" -> "Collect " + ProductionMath.format(order.goal) + " " + unit;
            case "golden" -> "Catch " + (int) order.goal + " golden moments";
            case "levels" -> "Buy " + (int) order.goal + " levels";
            default -> "Work a station by hand " + (int) order.goal + " times";
        };
    }
}
