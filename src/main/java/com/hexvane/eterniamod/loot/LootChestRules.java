package com.hexvane.eterniamod.loot;

/** Which chests become per player. Anything else stays an ordinary shared container. */
final class LootChestRules {
    private LootChestRules() {}
    static boolean rollGold(int rolledStacks,int capacity,java.util.Random random) {
        return rolledStacks<capacity && random.nextInt(4)==0;
    }
    /**
     * A chest qualifies only while the engine would roll it itself: an unrolled droplist on a block that opens as a
     * container, in a world that resolves spawners. Housing worlds are left alone so nothing built there changes. A
     * chest that already holds items keeps them, since nobody's copy could include them.
     */
    static boolean becomesPersonal(String droplist,boolean spawnersResolved,boolean housingWorld,boolean containerEmpty,boolean opensAsContainer) {
        return droplist!=null&&spawnersResolved&&!housingWorld&&containerEmpty&&opensAsContainer;
    }
    /** A marker copied into a housing world opens as the plain shared chest it is there. */
    static boolean opensPersonally(boolean marked,boolean housingWorld) {
        return marked&&!housingWorld;
    }
    /**
     * On open land a loot chest cannot be broken, because its loot is not all this player's. On claimed land it is part
     * of what the owner took, so anyone who may build there may break it. Administrators in Creative always can.
     */
    static boolean breakDenied(boolean marked,boolean housingWorld,boolean creative,java.util.function.BooleanSupplier buildsOnClaim) {
        return opensPersonally(marked,housingWorld)&&!creative&&!buildsOnClaim.getAsBoolean();
    }
}
