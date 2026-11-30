package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class SpatialAreaAnalysisIntegrationTest {
    private static final String ROOM_A = "0a_eccWETBGuaG6k73bRTn";
    private static final String ROOM_B = "05lSSY7kbDBPXHS0APVQBl";
    private static final String ZONE = "1fQRdG0af6AB_hTKuHWOWv";
    private static final String SPATIAL_ZONE = "1Nj8a8h_j2pAgTgPu42oxE";
    private static final String INSIDE = "15Xlqq10H00QVytxzwyjoE";
    private static final String WRONG_DECLARATION = "1L$gJjKBLAUfbEnUHWPdd_";
    private static final String STOREY_ONLY = "2FlEuc4Hz8yh6tdogQtfab";
    private static final String DUCT = "132UHpnbX8UPpCM9iGpwME";
    private static final String WALL = "31c64U4JnAWA3Jg4kAdDSf";
    private static final String OUTSIDE = "1g9sQGA4r5GPDm65_vhSaQ";
    private static final String FACE_CONTACT = "1oPXUC22bDS9PGp6QIoD5u";
    private static final String EDGE_CONTACT = "2Hs$$HfoP6Guia_dhql9w0";
    private static final String POINT_CONTACT = "1rslQBjln5lfARVfyQU7ef";
    private static final String NEAR_GAP = "3KNuIauNX69Q$XzvUjLBJr";
    private static final String FAR_GAP = "26DItiMv9DrRjjPJvetqVd";
    private static final String SMALL_OVERLAP = "1gXW_Sa1L4WvgpI52PyZVu";

    @Test void membershipFollowsSolidsRatherThanIfcContainment() throws Exception {
        assumeIfcOpenShell();
        var result = SpatialAreaAnalysis.analyze(Path.of("src/test/resources/spatial-export.ifc"), 1);
        var a = area(result, ROOM_A);
        var b = area(result, ROOM_B);
        var zone = area(result, ZONE);
        var spatialZone = area(result, SPATIAL_ZONE);
        assertEquals("INSIDE", status(a, INSIDE));
        assertEquals("INSIDE", status(a, WRONG_DECLARATION));
        assertEquals("INSIDE", status(b, STOREY_ONLY));
        assertEquals("CROSSING", status(a, DUCT));
        assertEquals("CROSSING", status(b, DUCT));
        assertEquals("CROSSING", status(a, WALL));
        assertEquals("CROSSING", status(b, WALL));
        assertEquals("INSIDE", status(zone, DUCT));
        assertEquals("INSIDE", status(spatialZone, DUCT));
        assertEquals("TOUCHING", status(a, FACE_CONTACT));
        assertEquals("TOUCHING", status(a, EDGE_CONTACT));
        assertEquals("TOUCHING", status(a, POINT_CONTACT));
        assertEquals("TOUCHING", status(zone, EDGE_CONTACT));
        assertEquals("CROSSING", status(a, SMALL_OVERLAP));
        var near = match(a, NEAR_GAP);
        assertEquals("TOUCHING", near.status());
        assertTrue(near.proximity());
        assertTrue(near.distanceMetres() > 0 && near.distanceMetres() < 0.001);
        assertTrue(a.matches().stream().noneMatch(match -> match.element().equals(FAR_GAP)));
        assertTrue(zone.members().containsAll(java.util.List.of(ROOM_A, ROOM_B)));
        assertEquals("INSIDE", status(named(result, "Nested zone"), DUCT));
        assertEquals("INSIDE", status(named(result, "Overlapping zone"), DUCT));
        assertEquals("CROSSING", status(named(result, "Disconnected zone"), DUCT));
        assertFalse(named(result, "Incomplete zone").diagnostics().isEmpty());
        assertTrue(named(result, "Incomplete zone").matches().isEmpty());
        assertTrue(named(result, "Cycle A").diagnostics().stream().anyMatch(text -> text.contains("Cyclic")));
        assertTrue(named(result, "Cycle A").matches().isEmpty());
        assertFalse(named(result, "No body").diagnostics().isEmpty());
        assertTrue(result.areas().stream().noneMatch(area -> area.matches().stream()
                .anyMatch(match -> match.element().equals(OUTSIDE))));
    }

    @Test void modelWithoutSpacesHasNoAreas() throws Exception {
        assumeIfcOpenShell();
        assertTrue(SpatialAreaAnalysis.analyze(Path.of("src/test/resources/TWO WALLS.ifc"), 1).areas().isEmpty());
    }

    @Test void millimetreModelUsesMetresForContactTolerance() throws Exception {
        assumeIfcOpenShell();
        var result = SpatialAreaAnalysis.analyze(Path.of("src/test/resources/spatial-export-mm.ifc"), 1);
        var room = area(result, ROOM_A);
        assertEquals("INSIDE", status(room, INSIDE));
        assertEquals("CROSSING", status(room, DUCT));
        var near = match(room, NEAR_GAP);
        assertEquals("TOUCHING", near.status());
        assertTrue(near.proximity());
        assertEquals(0.0005, near.distanceMetres(), 0.0001);
        assertTrue(room.matches().stream().noneMatch(match -> match.element().equals(FAR_GAP)));
    }

    private static SpatialAreaAnalysis.Area area(SpatialAreaAnalysis.Result result, String id) {
        return result.areas().stream().filter(area -> area.id().equals(id)).findFirst().orElseThrow();
    }
    private static SpatialAreaAnalysis.Area named(SpatialAreaAnalysis.Result result, String name) {
        return result.areas().stream().filter(area -> area.name().equals(name)).findFirst().orElseThrow();
    }
    private static String status(SpatialAreaAnalysis.Area area, String element) {
        return match(area, element).status();
    }
    private static SpatialAreaAnalysis.Match match(SpatialAreaAnalysis.Area area, String element) {
        return area.matches().stream().filter(match -> match.element().equals(element))
                .findFirst().orElseThrow();
    }
    private static void assumeIfcOpenShell() throws Exception {
        Process process = new ProcessBuilder("python3", "-c", "import ifcopenshell; assert ifcopenshell.version == '0.8.5'")
                .start();
        assumeTrue(process.waitFor() == 0, "IfcOpenShell 0.8.5 is unavailable");
    }
}
