package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

import org.apache.jena.query.DatasetFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;

class SpatialGraphExporterTest {
    @TempDir Path temporary;

    @Test void standaloneTurtleZipAndTrigRetainOwnedValuesOnly() throws Exception {
        Model general = ModelFactory.createDefaultModel();
        Model product = ModelFactory.createDefaultModel();
        Model property = ModelFactory.createDefaultModel();
        Resource first = general.createResource("https://example.org/space/one");
        Resource second = general.createResource("https://example.org/space/two");
        Resource element = product.createResource("https://example.org/element/shared");
        Resource unrelated = product.createResource("https://example.org/element/unrelated");
        Resource proximityElement = product.createResource("https://example.org/element/near");
        Resource storey = general.createResource("https://example.org/storey");
        general.add(first, RDF.type, BOT.space);
        general.add(second, RDF.type, BOT.space);
        general.add(storey, BOT.containsElement, unrelated);
        general.add(first, BOT.containsElement, unrelated); // declared containment must not leak
        product.add(element, RDF.type, BOT.element);
        product.add(unrelated, RDF.type, BOT.element);
        product.add(proximityElement, RDF.type, BOT.element);
        var custom = property.createProperty("https://example.org/custom#measurement");
        Resource owned = property.createResource("https://example.org/value/owned");
        Resource nested = property.createResource();
        property.add(element, custom, owned);
        property.add(owned, property.createProperty("https://example.org/value#detail"), nested);
        property.add(nested, property.createProperty("https://example.org/value#amount"),
                property.createTypedLiteral(42.5));
        property.add(nested, property.createProperty("https://example.org/value#unit"),
                property.createResource("http://qudt.org/vocab/unit/M"));
        property.add(unrelated, custom, property.createResource("https://example.org/value/unrelated"));
        ConversionResult conversion = ConversionResult.of(general, product, property,
                ModelFactory.createDefaultModel(), ModelFactory.createDefaultModel(),
                new ConversionGraphNames("urn:graph:product", "urn:graph:property", "urn:graph:manifest", "urn:graph:validation"));
        var byGuid = Map.of("space1", List.of(first), "space2", List.of(second),
                "shared", List.of(element), "unrelated", List.of(unrelated),
                "near", List.of(proximityElement));
        var match = new SpatialAreaAnalysis.Match("shared", "IfcFurnishingElement", "INSIDE", null,
                null, null, null);
        var analysis = new SpatialAreaAnalysis.Result(1.0, List.of(
                new SpatialAreaAnalysis.Area("space1", "IfcSpace", "Same name", List.of(), List.of(), List.of(match,
                        new SpatialAreaAnalysis.Match("near", "IfcFurnishingElement", "TOUCHING", null,
                                null, 0.0005, true))),
                new SpatialAreaAnalysis.Area("space2", "IfcSpace", "Same name", List.of(), List.of(), List.of(match))));
        try {
            Path ttl = temporary.resolve("one.ttl");
            SpatialGraphExporter.export(conversion, byGuid, analysis, List.of("space1"),
                    SpatialGraphExporter.DEFAULT_MATCHES, SpatialGraphExporter.Format.TURTLE, ttl);
            Model parsedTurtle = RDFDataMgr.loadModel(ttl.toString());
            try {
                assertGraph(parsedTurtle, first, element, unrelated, custom);
                assertFalse(parsedTurtle.contains(first, BOT.adjacentElement, proximityElement));
                assertTrue(parsedTurtle.contains(null, parsedTurtle.createProperty(
                        "https://w3id.org/ifctolbd/evidence#proximityOnly"),
                        parsedTurtle.createTypedLiteral(true)));
            }
            finally { parsedTurtle.close(); }

            Path zipPath = temporary.resolve("both.zip");
            SpatialGraphExporter.export(conversion, byGuid, analysis, List.of("space1", "space2"),
                    SpatialGraphExporter.DEFAULT_MATCHES, SpatialGraphExporter.Format.TURTLE, zipPath);
            try (ZipFile zip = new ZipFile(zipPath.toFile())) {
                assertEquals(2, zip.size());
                var entries = zip.stream().toList();
                assertNotEquals(entries.get(0).getName(), entries.get(1).getName());
                for (var entry : entries) {
                    assertFalse(entry.getName().contains("/"));
                    Model parsed = ModelFactory.createDefaultModel();
                    try {
                        RDFDataMgr.read(parsed, new ByteArrayInputStream(zip.getInputStream(entry).readAllBytes()), Lang.TURTLE);
                        assertTrue(parsed.contains(null, custom, owned));
                        assertFalse(parsed.containsResource(unrelated));
                    } finally { parsed.close(); }
                }
            }

            Path trig = temporary.resolve("both.trig");
            SpatialGraphExporter.export(conversion, byGuid, analysis, List.of("space1", "space2"),
                    SpatialGraphExporter.DEFAULT_MATCHES, SpatialGraphExporter.Format.TRIG, trig);
            var dataset = DatasetFactory.create();
            try {
                RDFDataMgr.read(dataset, trig.toUri().toString());
                int names = 0;
                for (var iterator = dataset.listNames(); iterator.hasNext(); ) { iterator.next(); names++; }
                assertEquals(2, names);
                assertTrue(dataset.getNamedModel(first.getURI() + "/spatial-graph")
                        .contains(first, BOT.containsElement, element));
            } finally { dataset.close(); }

            Path cancelled = temporary.resolve("cancel.zip");
            Thread.currentThread().interrupt();
            try {
                assertThrows(java.io.IOException.class, () -> SpatialGraphExporter.export(conversion, byGuid,
                        analysis, List.of("space1", "space2"), SpatialGraphExporter.DEFAULT_MATCHES,
                        SpatialGraphExporter.Format.TURTLE, cancelled));
            } finally { Thread.interrupted(); }
            assertFalse(Files.exists(cancelled));
        } finally { conversion.close(); general.close(); product.close(); property.close(); }
    }

    private static void assertGraph(Model model, Resource area, Resource element, Resource unrelated,
            org.apache.jena.rdf.model.Property custom) {
        assertTrue(model.contains(area, BOT.containsElement, element));
        assertFalse(model.containsResource(unrelated));
        assertTrue(model.contains(element, custom));
        assertTrue(model.contains(null, model.createProperty("https://example.org/value#amount"),
                model.createTypedLiteral(42.5)));
    }
}
