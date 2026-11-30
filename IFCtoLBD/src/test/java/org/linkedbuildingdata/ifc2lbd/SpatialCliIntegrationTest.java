package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;

import picocli.CommandLine;

@Tag("integration")
class SpatialCliIntegrationTest {
    @TempDir Path temporary;

    @Test void listingIdsRoundTripThroughZipExportWithPropertyChains() throws Exception {
        Process python = new ProcessBuilder("python3", "-c", "import ifcopenshell; assert ifcopenshell.version == '0.8.5'")
                .start();
        assumeTrue(python.waitFor() == 0, "IfcOpenShell 0.8.5 is unavailable");
        String input = Path.of("src/test/resources/spatial-export.ifc").toAbsolutePath().toString();
        PrintStream previous = System.out;
        ByteArrayOutputStream listing = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(listing, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            assertEquals(0, new CommandLine(new IFCtoLBDConverter_CLI())
                    .execute("--list-spatial-areas", input));
        } finally { System.setOut(previous); }
        List<String> ids = listing.toString(StandardCharsets.UTF_8).lines()
                .filter(line -> line.contains("\tIfcSpace\tRoom\t"))
                .map(line -> line.split("\t", 2)[0]).toList();
        assertEquals(2, ids.size());
        Path zipPath = temporary.resolve("rooms.zip");
        assertEquals(0, new CommandLine(new IFCtoLBDConverter_CLI()).execute(
                "--propertiesAsPropertySets", "--hasUnits", "--spatial-area", ids.get(0),
                "--spatial-area", ids.get(1), "--target_file", zipPath.toString(), input));
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            assertEquals(2, zip.size());
            java.util.Set<String> common = null;
            java.util.Set<String> observedMatches = new java.util.HashSet<>();
            boolean propertyFound = false;
            for (var entry : zip.stream().toList()) {
                Model model = ModelFactory.createDefaultModel();
                try {
                    RDFDataMgr.read(model, new ByteArrayInputStream(zip.getInputStream(entry).readAllBytes()), Lang.TURTLE);
                    var crossing = model.listStatements(null, model.createProperty(BOT.ns + "intersectingElement"),
                            (org.apache.jena.rdf.model.RDFNode) null).toList().stream()
                            .map(statement -> statement.getObject().asResource().getURI())
                            .collect(java.util.stream.Collectors.toSet());
                    assertFalse(crossing.isEmpty());
                    if (common == null) common = new java.util.HashSet<>(crossing);
                    else common.retainAll(crossing);
                    assertTrue(model.contains(null, model.createProperty(
                            "https://w3id.org/ifctolbd/evidence#hasGeometricMembership"),
                            (org.apache.jena.rdf.model.RDFNode) null));
                    var membership = model.createProperty("https://w3id.org/ifctolbd/evidence#hasGeometricMembership");
                    var classification = model.createProperty("https://w3id.org/ifctolbd/evidence#classification");
                    var element = model.createProperty("https://w3id.org/ifctolbd/evidence#element");
                    var geometry = model.createProperty("https://w3id.org/omg#hasGeometry");
                    var wkt = model.createProperty("http://www.opengis.net/ont/geosparql#asWKT");
                    for (var decision : model.listObjectsOfProperty(membership).toList()) {
                        var result = decision.asResource();
                        observedMatches.add(result.getProperty(classification).getString());
                        var matchedElement = result.getPropertyResourceValue(element);
                        assertNotNull(matchedElement);
                        var describedGeometry = matchedElement.getPropertyResourceValue(geometry);
                        assertNotNull(describedGeometry, "Matched element should have geometry: " + matchedElement);
                        assertTrue(model.contains(describedGeometry, wkt),
                                "Matched element should have WKT: " + matchedElement);
                    }
                    propertyFound |= model.contains(null, model.createProperty(
                            "https://w3id.org/ifctolbd/evidence#sourcePath"),
                            model.createLiteral("Pset_SpatialExportTest.FireRating"));
                    assertTrue(model.listStatements(null, null, (org.apache.jena.rdf.model.RDFNode) null).toList()
                            .stream().noneMatch(statement -> statement.toString().contains("1g9sQGA4r5GPDm65_vhSaQ")));
                } finally { model.close(); }
            }
            assertFalse(common.isEmpty(), "A shared crossing element keeps one LBD IRI across graphs");
            assertEquals(java.util.Set.of("INSIDE", "TOUCHING", "CROSSING"), observedMatches);
            assertTrue(propertyFound, "The owned OPM property chain reaches the source value");
        }
    }
}
