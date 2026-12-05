package com.hexvane.eterniamod.collections;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PetMotionTest {
    @Test void walkingPetsFindReachableFloorBelowOverhangs() {
        assertEquals(64, PetMotion.groundHeight(64, y -> y == 63 || y == 65));
        assertEquals(65, PetMotion.groundHeight(64, y -> y == 64));
        assertEquals(63, PetMotion.groundHeight(64.25, y -> y == 62 || y == 65));
        assertEquals(1, PetMotion.groundHeight(1, y -> y == 0));
        assertEquals(-1, PetMotion.groundHeight(64, y -> false));
        assertEquals(-1, PetMotion.groundHeight(64, y -> y == 57));
        assertEquals(59, PetMotion.groundHeight(64, y -> y == 58));
    }

    @Test void residentsStayVisibleToVisitorsNearTheEdgesOfLargeProperties() {
        var bounds = new PetMotion.Bounds(-220, -40, 0, 40);
        assertTrue(bounds.nearViewer(-219, 0));
        assertTrue(bounds.nearViewer(95, 0));
        assertFalse(bounds.nearViewer(96, 0));
        assertTrue(bounds.nearViewer(60, 100));
        assertFalse(bounds.nearViewer(70, 110));
    }

    @Test void propertyInsetContainsPetEnvelopeEvenAtNegativeWorldCoordinates() {
        var bounds=new PetMotion.Bounds(-24,-32,0,0);
        for(double value:new double[]{-1000,-32,-24,-1,0,1000}) {
            assertTrue(bounds.contains(bounds.x(value),bounds.z(value)));
            assertTrue(bounds.x(value)-.35>=bounds.minX());
            assertTrue(bounds.z(value)+.35<bounds.maxZ());
        }
    }
    @Test void largeTickNeverOvershootsAndInvalidTicksDoNotMovePet() {
        assertEquals(.065,PetMotion.floatStep(10,10),1e-9);
        assertEquals(0,PetMotion.floatStep(5,Double.NaN));
        assertEquals(0,PetMotion.floatStep(5,-1));
        assertThrows(IllegalArgumentException.class,()->new PetMotion.Bounds(0,0,1,1));
    }
    @Test void followerTrailsItsCurrentPositionAndDoesNotOrbitOnCameraTurns() {
        var a=PetMotion.follow(0,0,8,0,0);var b=PetMotion.follow(0,0,8,0,Math.PI);
        assertEquals(a,b);assertEquals(6.2,a.x(),1e-9);assertEquals(0,a.z());
        var corner=PetMotion.follow(6,0,8,6,0);
        assertTrue(corner.x()>6&&corner.x()<8);assertTrue(corner.z()>0&&corner.z()<6);
        assertEquals(1.8,Math.hypot(8-corner.x(),6-corner.z()),1e-9);
        assertEquals(new PetMotion.Point(0,0),PetMotion.follow(0,0,0,1,Math.PI/2));
    }
    @Test void aDistantWanderTargetNeverTeleportsAResident() {
        assertEquals(.65,30*PetMotion.floatStep(30,1),1e-9);
        assertFalse(PetMotion.catchUp(false, 30 * 30));
        assertTrue(PetMotion.catchUp(true, 30 * 30));
        assertFalse(PetMotion.catchUp(true, 12 * 12));
    }
    @Test void lostFollowerRecoversBehindOwner() {
        assertEquals(PetMotion.behind(100,100,Math.PI/2),PetMotion.follow(0,0,100,100,Math.PI/2));
    }
}
