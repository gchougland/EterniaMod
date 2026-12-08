package com.hexvane.eterniamod.collections;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LitterBearersTest {
    @Test void bearersStayInFrontOfALitterFacingAnyWay() {
        // Yaw 0 faces -Z, so the front bearers (+Z in the model) stand at -Z and the model's left (+X) is at -X.
        var front=LitterBearers.offset(1,1.3,0);
        assertEquals(-1,front[0],1e-9);assertEquals(-1.3,front[1],1e-9);
        // Turned to face +X (yaw -90 degrees), the front of the litter is +X.
        var east=LitterBearers.offset(0,1.3,-Math.PI/2);
        assertEquals(1.3,east[0],1e-9);assertEquals(0,east[1],1e-9);
        for(double yaw=-3;yaw<3;yaw+=.5){var o=LitterBearers.offset(1,1.3,yaw);assertEquals(Math.hypot(1,1.3),Math.hypot(o[0],o[1]),1e-9);}
    }
    @Test void clipFollowsTheLittersSpeed() {
        assertEquals("Idle",LitterBearers.movement(0));
        assertEquals("Walk",LitterBearers.movement(1.65));
        assertEquals("Run",LitterBearers.movement(5.5));
    }

    @Test
    void bearersKeepTheirBuildButAlwaysHaveALightSkinTone(){
        assertEquals("Muscular.01",LitterBearers.body("Muscular.53","01"));
        assertEquals("Default.09",LitterBearers.body("Goblin.14","09"));
        assertEquals("Default.15",LitterBearers.body(null,"15"));
    }
}
