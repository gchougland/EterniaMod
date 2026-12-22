package com.hexvane.eterniamod.ui;

import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContentImagesTest {
    @Test void allBundledShopAndSeasonRewardsHavePackagedArtwork() throws Exception {
        var contentId=Pattern.compile("\"contentId\"\\s*:\\s*\"([^\"]+)\"");
        int checked=0;
        for(String directory:List.of("CrownShop","Seasons")) {
            try(var files=Files.walk(Path.of("src/main/resources/Server/EterniaMod",directory))) {
                for(var file:files.filter(p->p.toString().endsWith(".json")).toList()) {
                    var ids=contentId.matcher(Files.readString(file));
                    while(ids.find()) {
                        String id=ids.group(1),image=ContentImages.path(id,false);
                        assertNotEquals("EterniaMod/Icons/collection.png",image,id);
                        assertNotNull(getClass().getClassLoader().getResource("Common/UI/Custom/"+image),id);
                        checked++;
                    }
                }
            }
        }
        assertTrue(checked>=15,"Inspect the actual catalog and both season tracks");
    }

    @Test void nestedAndSingleSegmentEntitlementsResolveWithoutAllowingPaths() {
        assertEquals("EterniaMod/Icons/season.png",ContentImages.path("eternia:season_paid/eternia/foundations",false));
        assertEquals("EterniaMod/Icons/move.png",ContentImages.path("eternia:plot_move_credit",false));
        assertEquals("EterniaMod/Icons/wardrobe.png",ContentImages.path("eternia:wearable/future_jacket",true));
        for(String id:Arrays.asList(null,"","eternia:prop/../../secret","eternia:prop//cacti","eternia:prop\\cacti","https://example.com/image.png"))
            assertEquals("EterniaMod/Icons/collection.png",ContentImages.path(id,false));
    }

    @Test void vouchersAndCrownsHaveTheirOwnPictures() {
        for(var expected:java.util.Map.of("voucher/house_hex","voucherHouse","voucher/production_hex","voucherProduction","voucher/plot","charter","currency/crowns","crown").entrySet()) {
            String image=ContentImages.path("eternia:"+expected.getKey(),false);
            assertEquals("EterniaMod/Icons/"+expected.getValue()+".png",image);
            assertNotNull(getClass().getClassLoader().getResource("Common/UI/Custom/"+image),image);
        }
    }

    @Test void mountsShowTheirOwnSquareIcon() throws Exception {
        for(String id:List.of("mount/horse","mount/royal_litter","mount/fafnir")) {
            String image=ContentImages.path("eternia:"+id,false);
            assertEquals("EterniaMod/Catalog/"+id+"/icon.png",image);
            try(var stream=getClass().getClassLoader().getResourceAsStream("Common/UI/Custom/"+image)) {
                assertNotNull(stream);var decoded=ImageIO.read(stream);assertNotNull(decoded);
                assertEquals(decoded.getWidth(),decoded.getHeight());
            }
        }
    }

    @Test void actualCollectionPreviewsTakePrecedenceAndKeepTheirFrameRatio() throws Exception {
        for(String id:List.of("wearable/citadel_jacket","outfit/citadel_traveler","pet/rootling","pet/corn_buddy","pet/corn_buddy_crowned")) {
            for(boolean screenshot:List.of(false,true)) {
                String image=screenshot?ContentImages.previewAsset("eternia:"+id):ContentImages.path("eternia:"+id,false);
                assertEquals("EterniaMod/Catalog/"+id+"/"+(screenshot?"screenshot":"icon")+".png",image);
                try(var stream=getClass().getClassLoader().getResourceAsStream((screenshot?"Common/":"Common/UI/Custom/")+image)) {
                    assertNotNull(stream);var decoded=ImageIO.read(stream);assertNotNull(decoded);
                    assertEquals(screenshot?1.6:1,(double)decoded.getWidth()/decoded.getHeight(),.001);
                }
            }
        }
    }
}
