package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.QtoReadinessService.Profile;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

class QtoReadinessServiceTest {
	private static final String BASE = "https://example.test/";
	private static final String REVISION = BASE + "revisions/1";
	private static final String WALL = BASE + "wall/1";

	@Test
	void elementCountDoesNotRequireMaterialOrVolume() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		topology.createResource(WALL).addProperty(RDF.type, BOT.element);
		var count = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.ELEMENT_COUNT);
		var material = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.MATERIAL_VOLUME);
		assertTrue(count.ready());
		assertTrue(count.findings().isEmpty());
		assertFalse(material.ready());
		assertTrue(material.findings().stream().anyMatch(f -> f.code().equals("MISSING_MATERIAL_ASSIGNMENT")));
		assertTrue(material.findings().stream().anyMatch(f -> f.code().equals("MISSING_NET_VOLUME")));
	}

	@Test
	void declaredVolumeIsReadyForReviewButNotIndependentlyChecked() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		topology.createResource(WALL).addProperty(RDF.type, BOT.element);
		volume(quantities, "q1", "declared", "5.6");
		long sourceSize = quantities.size();
		var first = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.NET_SOLID_VOLUME);
		var second = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.NET_SOLID_VOLUME);
		assertTrue(first.ready());
		assertEquals("NO_INDEPENDENT_VOLUME_CHECK", first.findings().getFirst().code());
		assertEquals(first.findings().getFirst().iri(), second.findings().getFirst().iri());
		Model findings = first.toModel();
		try {
			assertTrue(findings.contains(null, findings.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"),
					"NO_INDEPENDENT_VOLUME_CHECK"));
		} finally { findings.close(); }
		assertEquals(sourceSize, quantities.size());
	}

	@Test
	void duplicateAndUnresolvedVolumesBlockTakeoff() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		topology.createResource(WALL).addProperty(RDF.type, BOT.element);
		Resource first = volume(quantities, "q1", "declared", "5.6");
		volume(quantities, "q2", "declared", "5.6");
		first.removeAll(quantities.createProperty(UnitResolver.QUDT_SCHEMA + "unit"));
		first.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"), "UNRESOLVED_UNIT");
		var report = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.NET_SOLID_VOLUME);
		assertFalse(report.ready());
		assertTrue(report.findings().stream().anyMatch(f -> f.code().equals("DUPLICATE_DECLARED_NET_VOLUME")));
		assertTrue(report.findings().stream().anyMatch(f -> f.code().equals("UNRESOLVED_UNIT")));
	}

	@Test
	void unverifiedGeometryAndMissingRoomBoundaryRemainVisible() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		topology.createResource(WALL).addProperty(RDF.type, BOT.element);
		volume(quantities, "q1", "declared", "5.6");
		Resource geometry = volume(quantities, "g1", "geometry-derived", "5.6");
		geometry.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"),
				"backend-default-unverified");
		geometry.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"),
				"OPENING_TREATMENT_UNVERIFIED");
		var volume = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.NET_SOLID_VOLUME);
		assertFalse(volume.ready());
		assertTrue(volume.findings().stream().anyMatch(f -> f.code().equals("OPENING_TREATMENT_UNVERIFIED")));
		assertTrue(volume.findings().stream().anyMatch(f -> f.code().equals("OPENING_TREATMENT_INCOMPARABLE")));
		String roomIri = BASE + "room/1";
		topology.createResource(roomIri).addProperty(RDF.type, BOT.space);
		var room = QtoReadinessService.check(topology, quantities, roomIri, REVISION,
				Profile.ROOM_FACING_FINISH_AREA);
		assertFalse(room.ready());
		assertEquals("MISSING_ROOM_BOUNDARY", room.findings().getFirst().code());
		Resource interfacePatch = topology.createResource(BASE + "interface/1")
				.addProperty(RDF.type, BOT.bot_interface)
				.addProperty(BOT.bot_interfaceOf, topology.createResource(roomIri));
		Resource patchArea = quantities.createResource(BASE + "qto/patch/1")
				.addProperty(RDF.type, quantities.createResource(QtoDeclaredQuantities.NS + "Observation"))
				.addProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "subject"),
						quantities.createResource(interfacePatch.getURI()))
				.addProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "revision"),
						quantities.createResource(REVISION))
				.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "method"), "geometry-derived")
				.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "name"), "NetFinishArea");
		assertTrue(patchArea.isURIResource());
		var incomplete = QtoReadinessService.check(topology, quantities, roomIri, REVISION,
				Profile.ROOM_FACING_FINISH_AREA);
		assertFalse(incomplete.ready());
		assertEquals("ROOM_PATCH_VALIDATION_UNAVAILABLE", incomplete.findings().getFirst().code());
	}

	@Test
	void directMaterialStillNeedsMaterialSpecificVolume() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource wall = topology.createResource(WALL).addProperty(RDF.type, BOT.element);
		Resource assignment = topology.createResource(BASE + "assignment/1");
		wall.addProperty(IFCtoLBDMapping.materialAssignment, assignment);
		volume(quantities, "q1", "declared", "5.6");
		var layer = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.MATERIAL_VOLUME);
		assertFalse(layer.ready());
		assertTrue(layer.findings().stream().anyMatch(f -> f.code().equals("MATERIAL_ALLOCATION_REQUIRED")));
		assignment.addProperty(IFCtoLBDMapping.assignedMaterial, topology.createResource(BASE + "material/concrete"));
		var direct = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.MATERIAL_VOLUME);
		assertFalse(direct.ready());
		assertTrue(direct.findings().stream().anyMatch(f -> f.code().equals("HOST_VOLUME_NOT_MATERIAL_VOLUME")));
	}

	@Test
	void excludesUnresolvedConflictAndRequiresExplicitTolerance() throws Exception {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		topology.createResource(WALL).addProperty(RDF.type, BOT.element);
		Resource declared = volume(quantities, "q1", "declared", "5.88");
		Resource geometry = volume(quantities, "g1", "geometry-derived", "5.6");
		for (Resource observation : java.util.List.of(declared, geometry)) {
			observation.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "quantityKind"), "Volume");
			observation.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "scope"), "whole-element");
			observation.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"),
					"net-verified");
		}
		var pending = QtoReadinessService.check(topology, quantities, WALL, REVISION, Profile.NET_SOLID_VOLUME);
		assertFalse(pending.ready());
		assertEquals("RECONCILIATION_REQUIRED", pending.findings().getFirst().code());
		var tolerance = new QtoReconciler.Tolerance(BigDecimal.ZERO, new BigDecimal("0.01"));
		var conflict = QtoReadinessService.check(topology, quantities, WALL, REVISION,
				Profile.NET_SOLID_VOLUME, tolerance);
		assertFalse(conflict.ready());
		assertEquals("CONFLICTING_NET_VOLUME", conflict.findings().getFirst().code());
		Model findings = conflict.toModel();
		try {
			String sparql = Files.readString(Path.of("..", "examples", "quantity-takeoff",
					"readiness-findings.rq"));
			try (var query = QueryExecutionFactory.create(QueryFactory.create(sparql), findings)) {
				var rows = query.execSelect();
				assertEquals("CONFLICTING_NET_VOLUME", rows.next().getLiteral("code").getString());
				assertTrue(rows.hasNext()); // Both candidate IRIs remain inspectable evidence.
			}
			Model combined = ModelFactory.createDefaultModel().add(quantities).add(findings);
			try {
				String conflictQuery = Files.readString(Path.of("..", "examples", "quantity-takeoff",
						"conflicting-wall-volumes.rq"));
				try (var query = QueryExecutionFactory.create(QueryFactory.create(conflictQuery), combined)) {
					var rows = query.execSelect();
					java.util.Set<String> values = new java.util.HashSet<>();
					while (rows.hasNext()) values.add(rows.next().getLiteral("value").getLexicalForm());
					assertEquals(java.util.Set.of("5.88", "5.6"), values);
				}
			} finally { combined.close(); }
		} finally { findings.close(); }
		geometry.removeAll(quantities.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"));
		geometry.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"),
				new BigDecimal("5.88"));
		var agreement = QtoReadinessService.check(topology, quantities, WALL, REVISION,
				Profile.NET_SOLID_VOLUME, tolerance);
		assertTrue(agreement.ready());
		assertEquals("AGREEMENT_NOT_ACCURACY", agreement.findings().getFirst().code());
	}

	private static Resource volume(Model model, String id, String method, String value) {
		Resource observation = model.createResource(BASE + "qto/" + id);
		observation.addProperty(RDF.type, model.createResource(QtoDeclaredQuantities.NS + "Observation"));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "subject"), model.createResource(WALL));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "revision"), model.createResource(REVISION));
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "method"), method);
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "name"), "NetVolume");
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"), new BigDecimal(value));
		observation.addProperty(model.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
				model.createResource(UnitResolver.QUDT_UNIT + "M3"));
		return observation;
	}
}
