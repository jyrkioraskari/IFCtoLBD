package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QtoRevisionComparisonTest {
	@TempDir Path temp;
	private static final String BASE = "https://example.test/";
	private static final String MODEL = BASE + "model/1";
	private static final String OLD = MODEL + "/revisions/1";
	private static final String NEW = MODEL + "/revisions/2";
	private static final String WALL = BASE + "wall/1";

	@Test
	void separatesDeclarationGeometryMaterialAdditionsAndRemovals() {
		Model before = ModelFactory.createDefaultModel();
		Model after = ModelFactory.createDefaultModel();
		observation(before, MODEL, OLD, WALL, "declared-old", "declared", "NetVolume", "5.6")
				.addProperty(before.createProperty(QtoDeclaredQuantities.NS + "material"),
						before.createResource(BASE + "material/concrete"));
		observation(after, MODEL, NEW, WALL, "declared-new", "declared", "NetVolume", "5.88")
				.addProperty(after.createProperty(QtoDeclaredQuantities.NS + "material"),
						after.createResource(BASE + "material/brick"));
		observation(before, MODEL, OLD, WALL, "geometry-old", "geometry-derived", "NetVolume", "5.6")
				.addLiteral(before.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"), "net-verified");
		observation(after, MODEL, NEW, WALL, "geometry-new", "geometry-derived", "NetVolume", "6")
				.addLiteral(after.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"), "net-verified");
		observation(before, MODEL, OLD, WALL, "removed", "declared", "GrossVolume", "6");
		observation(after, MODEL, NEW, WALL, "added", "declared", "MaterialVolume", "5");
		var report = QtoRevisionComparison.compare(before, after, MODEL, OLD, NEW);
		Set<String> codes = report.changes().stream().map(QtoRevisionComparison.Change::code)
				.collect(Collectors.toSet());
		assertEquals(Set.of("REVISED_DECLARATION", "GEOMETRY_CHANGE", "MATERIAL_CHANGE",
				"ADDED", "REMOVED"), codes);
		var declaration = report.changes().stream().filter(c -> c.code().equals("REVISED_DECLARATION"))
				.findFirst().orElseThrow();
		assertEquals(0, declaration.delta().compareTo(new BigDecimal("0.28")));
		Model graph = report.toModel();
		try {
			assertTrue(graph.contains(graph.createResource(declaration.iri()),
					graph.createProperty(QtoDeclaredQuantities.NS + "previousRevision"),
					graph.createResource(OLD)));
		} finally { graph.close(); }
	}

	@Test
	void keepsRuleChangesSeparateFromDesignAttribution() {
		Model before = ModelFactory.createDefaultModel();
		Model after = ModelFactory.createDefaultModel();
		Resource oldObservation = observation(before, MODEL, OLD, WALL, "patch-old", "rule-derived", "NetFinishArea", "28");
		Resource newObservation = observation(after, MODEL, NEW, WALL, "patch-new", "rule-derived", "NetFinishArea", "28.75");
		for (Resource resource : new Resource[] { oldObservation, newObservation })
			resource.addLiteral(resource.getModel().createProperty(QtoDeclaredQuantities.NS + "profile"), "finish");
		oldObservation.addLiteral(before.createProperty(QtoDeclaredQuantities.NS + "profileVersion"), "1.0.0");
		newObservation.addLiteral(after.createProperty(QtoDeclaredQuantities.NS + "profileVersion"), "1.0.1");
		var report = QtoRevisionComparison.compare(before, after, MODEL, OLD, NEW);
		assertEquals(1, report.changes().size());
		assertEquals("RULE_CHANGE", report.changes().getFirst().code());
		assertNull(report.changes().getFirst().delta());
	}

	@Test
	void refusesCrossModelMergeAndReportsChangedSubjectIdentity() {
		Model before = ModelFactory.createDefaultModel();
		Model after = ModelFactory.createDefaultModel();
		observation(before, MODEL, OLD, BASE + "wall/old", "old", "declared", "NetVolume", "5.6");
		observation(after, MODEL, NEW, BASE + "wall/new", "new", "declared", "NetVolume", "5.6");
		var report = QtoRevisionComparison.compare(before, after, MODEL, OLD, NEW);
		assertEquals(1, report.changes().size());
		assertEquals("UNRESOLVED_IDENTITY", report.changes().getFirst().code());
		Model foreign = ModelFactory.createDefaultModel();
		observation(foreign, BASE + "model/other", NEW, BASE + "wall/new", "foreign", "declared",
				"NetVolume", "5.6");
		assertThrows(IllegalArgumentException.class,
				() -> QtoRevisionComparison.compare(before, foreign, MODEL, OLD, NEW));
	}

	@Test
	void duplicateObservationIdentityRemainsUnresolved() {
		Model before = ModelFactory.createDefaultModel();
		Model after = ModelFactory.createDefaultModel();
		observation(before, MODEL, OLD, WALL, "a", "declared", "NetVolume", "5.6");
		observation(before, MODEL, OLD, WALL, "b", "declared", "NetVolume", "5.7");
		observation(after, MODEL, NEW, WALL, "c", "declared", "NetVolume", "5.6");
		var report = QtoRevisionComparison.compare(before, after, MODEL, OLD, NEW);
		assertEquals("UNRESOLVED_IDENTITY", report.changes().getFirst().code());
		assertFalse(report.changes().stream().anyMatch(change -> change.code().equals("REVISED_DECLARATION")));
	}

	@Test
	void standaloneCliWritesQueryableChangesAndProtectsExistingOutput() throws Exception {
		Path previousFile = temp.resolve("previous.ttl");
		Path currentFile = temp.resolve("current.ttl");
		Path output = temp.resolve("changes.ttl");
		Model before = ModelFactory.createDefaultModel();
		Model after = ModelFactory.createDefaultModel();
		try {
			observation(before, MODEL, OLD, WALL, "old", "declared", "NetVolume", "5.6");
			observation(after, MODEL, NEW, WALL, "new", "declared", "NetVolume", "5.88");
			try (var stream = Files.newOutputStream(previousFile)) {
				RDFDataMgr.write(stream, before, RDFFormat.TURTLE_PRETTY);
			}
			try (var stream = Files.newOutputStream(currentFile)) {
				RDFDataMgr.write(stream, after, RDFFormat.TURTLE_PRETTY);
			}
		} finally { before.close(); after.close(); }
		var report = QtoRevisionComparison_CLI.run(previousFile, currentFile, MODEL, OLD, NEW, output);
		assertEquals(1, report.changes().size());
		Model graph = ModelFactory.createDefaultModel();
		try {
			RDFDataMgr.read(graph, output.toUri().toString());
			String query = Files.readString(Path.of("../examples/quantity-takeoff/revision-changes.rq"));
			try (var execution = QueryExecutionFactory.create(QueryFactory.create(query), graph)) {
				var results = execution.execSelect();
				assertTrue(results.hasNext());
				var row = results.next();
				assertEquals("REVISED_DECLARATION", row.getLiteral("code").getString());
				assertEquals(0, new BigDecimal(row.getLiteral("delta").getLexicalForm())
						.compareTo(new BigDecimal("0.28")));
				assertFalse(results.hasNext());
			}
		} finally { graph.close(); }
		assertThrows(IllegalArgumentException.class,
				() -> QtoRevisionComparison_CLI.run(previousFile, currentFile, MODEL, OLD, NEW, output));
	}

	private static Resource observation(Model model, String modelIri, String revisionIri,
			String subjectIri, String id, String method, String name, String value) {
		Resource observation = model.createResource(modelIri + "/qto/" + id);
		observation.addProperty(RDF.type, model.createResource(QtoDeclaredQuantities.NS + "Observation"));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "model"), model.createResource(modelIri));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "revision"),
				model.createResource(revisionIri));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "subject"),
				model.createResource(subjectIri));
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "globalId"), "wall-guid");
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "method"), method);
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "name"), name);
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "quantityKind"), "Volume");
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"), new BigDecimal(value));
		observation.addProperty(model.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
				model.createResource(UnitResolver.QUDT_UNIT + "M3"));
		return observation;
	}
}
