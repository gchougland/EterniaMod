package com.hexvane.eterniamod.collections;

/** Pure movement bounds shared by spawning and the cosmetic tick. */
public final class PetMotion {
    public record Point(double x,double z) {}
    /** Follow from the pet's current position, keeping a small resting distance without orbiting on turns. */
    public static Point follow(double petX,double petZ,double ownerX,double ownerZ,double yaw) {
        double dx=ownerX-petX,dz=ownerZ-petZ,distance=Math.hypot(dx,dz),gap=1.8;
        if(distance>12)return behind(ownerX,ownerZ,yaw);
        if(distance<=gap)return new Point(petX,petZ);
        return new Point(ownerX-dx/distance*gap,ownerZ-dz/distance*gap);
    }
    public static Point behind(double x,double z,double yaw){return new Point(x+Math.sin(yaw)*1.8,z+Math.cos(yaw)*1.8);}
    public record Bounds(double minX,double minZ,double maxX,double maxZ) {
        public Bounds { if (!Double.isFinite(minX+minZ+maxX+maxZ) || maxX-minX<2 || maxZ-minZ<2) throw new IllegalArgumentException("Invalid pet property bounds"); }
        public double x(double value) { return Math.clamp(value,minX+1,maxX-1); }
        public double z(double value) { return Math.clamp(value,minZ+1,maxZ-1); }
        public boolean contains(double x,double z) { return x>=minX+1 && x<=maxX-1 && z>=minZ+1 && z<=maxZ-1; }
        boolean nearViewer(double x, double z) {
            double dx = x - Math.clamp(x, minX, maxX);
            double dz = z - Math.clamp(z, minZ, maxZ);
            return dx * dx + dz * dz < 96 * 96;
        }
    }
    /** A supporting block ends one block above its base. Only look as high as the pet can step. */
    static double groundHeight(double feet, java.util.function.IntPredicate solid) {
        int highest = (int)Math.floor(feet);
        for (int y = highest; y >= highest - 6 && y >= 0; y--) {
            if (solid.test(y)) return y + 1;
        }
        return feet;
    }

    /** Walking pets cover ground at a steady pace that rises with distance, so they stroll near the owner and run to catch up. */
    public static Point walk(double x,double z,double targetX,double targetZ,double dt) {
        double dx=targetX-x,dz=targetZ-z,distance=Math.hypot(dx,dz);
        if(!Double.isFinite(distance+dt)||dt<=0||distance<1e-6)return new Point(x,z);
        double step=Math.min(distance,Math.clamp(distance*2.2,1.2,6.5)*Math.min(dt,.1));
        return new Point(x+dx/distance*step,z+dz/distance*step);
    }
    /** Only a following pet catches up instantly when its owner travels away. */
    static boolean catchUp(boolean following, double distanceSquared) { return following && distanceSquared > 144; }

    /** Keep a floating pet's speed bounded even when its next waypoint is across a large estate. */
    static double floatStep(double distance,double dt) {
        if(distance<=0||dt<=0||!Double.isFinite(distance+dt))return 0;
        return Math.min(3,6.5/distance)*Math.min(dt,.1);
    }
    private PetMotion() {}
}
