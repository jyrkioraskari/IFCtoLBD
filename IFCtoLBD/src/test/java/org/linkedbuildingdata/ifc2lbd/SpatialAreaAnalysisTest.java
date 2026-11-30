package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class SpatialAreaAnalysisTest {
    @Test void selectsWindowsPythonWithoutOverridingExplicitChoice() {
        assertEquals("python", SpatialAreaAnalysis.pythonExecutable("Windows 11", null));
        assertEquals("python3", SpatialAreaAnalysis.pythonExecutable("Linux", null));
        assertEquals("C:\\Python314\\python.exe", SpatialAreaAnalysis.pythonExecutable("Windows 11",
                "C:\\Python314\\python.exe"));
    }

    @Test void previewUsesMappedElementTypeSelection() {
        var area = new SpatialAreaAnalysis.Area("room", "IfcSpace", "Room", java.util.List.of(),
                java.util.List.of(), java.util.List.of(
                        new SpatialAreaAnalysis.Match("kept", "IfcWall", "INSIDE", null, null, null, null),
                        new SpatialAreaAnalysis.Match("filtered", "IfcDoor", "INSIDE", null, null, null, null)));
        var analysis = SpatialAreaAnalysis.withMappedElements(new SpatialAreaAnalysis.Result(1, java.util.List.of(area)),
                java.util.Map.of("kept", java.util.List.of(org.apache.jena.rdf.model.ResourceFactory
                        .createResource("urn:element:kept"))));
        assertEquals(java.util.List.of("kept"), analysis.areas().get(0).matches().stream()
                .map(SpatialAreaAnalysis.Match::element).toList());
    }

    @Test void rejectsInvalidToleranceBeforeStartingBackend() {
        Path fixture = Path.of("src/test/resources/spatial-export.ifc");
        assertThrows(IllegalArgumentException.class, () -> SpatialAreaAnalysis.analyze(fixture, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> SpatialAreaAnalysis.analyze(fixture, -1));
    }

    @Test void reportsUnavailableBackend() {
        String previous = System.getProperty("ifctolbd.ifcopenshell.python");
        System.setProperty("ifctolbd.ifcopenshell.python", "ifctolbd-python-not-installed");
        try {
            assertThrows(IOException.class, () -> SpatialAreaAnalysis.analyze(
                    Path.of("src/test/resources/spatial-export.ifc"), 1));
        } finally {
            if (previous == null) System.clearProperty("ifctolbd.ifcopenshell.python");
            else System.setProperty("ifctolbd.ifcopenshell.python", previous);
        }
    }
}
