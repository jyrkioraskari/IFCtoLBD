package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.QtoRoomFacingSurface.Input;
import org.linkedbuildingdata.ifc2lbd.QtoRoomFacingSurface.Region;
import org.linkedbuildingdata.ifc2lbd.QtoRoomFacingSurface.Reveal;
import org.linkedbuildingdata.ifc2lbd.QtoRoomFacingSurface.Side;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Polygon;

class QtoRoomFacingSurfaceTest {
	private static final String BASE = "https://example.test/";
	private static final String MODEL = BASE + "model/1";
	private static final String REVISION = MODEL + "/revisions/1";
	private static final String WALL = BASE + "wall/shared";
	private static final String ROOM_A = BASE + "room/a";
	private static final String ROOM_B = BASE + "room/b";
	private static final String BOUNDARY_A = BASE + "boundary/a";
	private static final String BOUNDARY_B = BASE + "boundary/b";
	private final GeometryFactory geometry = new GeometryFactory();

	@Test
	void sharedWallCountsOnePatchPerRoomAndDeductsOpeningOnce() throws Exception {
		Model topology = ModelFactory.createDefaultModel();
		boundary(topology, BOUNDARY_A, ROOM_A);
		boundary(topology, BOUNDARY_B, ROOM_B);
		Polygon face = rectangle(0, 0, 10, 3);
		Region opening = new Region(rectangle(2, 0, 4, 1), BASE + "opening/1");
		var left = QtoRoomFacingSurface.measure(topology, input(ROOM_A, BOUNDARY_A,
				Side.SIDE_A, face, List.of(opening, opening), List.of(), List.of()));
		var right = QtoRoomFacingSurface.measure(topology, input(ROOM_B, BOUNDARY_B,
				Side.SIDE_B, face, List.of(opening), List.of(), List.of()));
		var leftSinglePath = QtoRoomFacingSurface.measure(topology, input(ROOM_A, BOUNDARY_A,
				Side.SIDE_A, face, List.of(opening), List.of(), List.of()));
		assertEquals(0, left.grossSquareMetres().compareTo(new BigDecimal("30")));
		assertEquals(0, left.openingDeductionSquareMetres().compareTo(new BigDecimal("2")));
		assertEquals(0, left.netSquareMetres().compareTo(new BigDecimal("28")));
		assertEquals(0, right.netSquareMetres().compareTo(new BigDecimal("28")));
		assertNotEquals(left.patchIri(), right.patchIri());
		var room = QtoRoomFacingSurface.aggregateByRoom(List.of(left, leftSinglePath, right), ROOM_A, REVISION);
		assertEquals(0, room.squareMetres().compareTo(new BigDecimal("28")));
		assertEquals(1, room.patchIris().size());
		assertEquals(0, left.netSquareMetres().add(right.netSquareMetres())
				.compareTo(new BigDecimal("56")));
		var conflictingEvidence = QtoRoomFacingSurface.measure(topology, input(ROOM_A, BOUNDARY_A,
				Side.SIDE_A, face,
				List.of(new Region(rectangle(2, 0, 4, 1), BASE + "opening/different-source")),
				List.of(), List.of()));
		assertThrows(IllegalArgumentException.class, () -> QtoRoomFacingSurface.aggregateByRoom(
				List.of(left, conflictingEvidence), ROOM_A, REVISION));
		Model output = left.toModel();
		try {
			Resource patch = output.createResource(left.patchIri());
			assertTrue(patch.hasProperty(BOT.bot_interfaceOf, output.createResource(ROOM_A)));
			assertTrue(patch.hasProperty(BOT.bot_interfaceOf, output.createResource(WALL)));
			assertTrue(output.createResource(left.observationIri())
					.hasProperty(output.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"),
							"SUPPLIED_PATCH_GEOMETRY_UNVERIFIED"));
			Model second = right.toModel();
			try { output.add(second); }
			finally { second.close(); }
			String sparql = Files.readString(Path.of("..", "examples", "quantity-takeoff",
					"provisional-finish-area-by-room.rq"));
			try (var query = QueryExecutionFactory.create(QueryFactory.create(sparql), output)) {
				var rows = query.execSelect();
				assertEquals(0, new BigDecimal(rows.next().getLiteral("provisionalSquareMetres")
						.getLexicalForm()).compareTo(new BigDecimal("28")));
				assertEquals(0, new BigDecimal(rows.next().getLiteral("provisionalSquareMetres")
						.getLexicalForm()).compareTo(new BigDecimal("28")));
				assertEquals(false, rows.hasNext());
			}
		} finally { output.close(); }
	}

	@Test
	void unionsOverlappingOpeningsAndContactsBeforeSubtraction() {
		Model topology = ModelFactory.createDefaultModel();
		boundary(topology, BOUNDARY_A, ROOM_A);
		var result = QtoRoomFacingSurface.measure(topology, input(ROOM_A, BOUNDARY_A,
				Side.SIDE_A, rectangle(0, 0, 4, 3),
				List.of(new Region(rectangle(0, 0, 2, 1), BASE + "opening/1"),
						new Region(rectangle(10, 10, 11, 11), BASE + "opening/outside")),
				List.of(new Region(rectangle(1, 0, 3, 1), BASE + "contact/1")),
				List.of(new Reveal(new BigDecimal("0.4"), BASE + "reveal/1"))));
		assertEquals(0, result.grossSquareMetres().compareTo(new BigDecimal("12")));
		assertEquals(0, result.openingDeductionSquareMetres().compareTo(new BigDecimal("2")));
		assertEquals(0, result.contactExclusionSquareMetres().compareTo(new BigDecimal("1")));
		assertEquals(0, result.netSquareMetres().compareTo(new BigDecimal("9.4")));
	}

	@Test
	void ruleVersionChangesOpeningSelectionWithoutChangingPatchIdentity() {
		Model topology = ModelFactory.createDefaultModel();
		boundary(topology, BOUNDARY_A, ROOM_A);
		Input input = input(ROOM_A, BOUNDARY_A, Side.SIDE_A, rectangle(0, 0, 10, 3),
				List.of(new Region(rectangle(0, 0, 0.25, 1), BASE + "opening/below"),
						new Region(rectangle(1, 0, 1.5, 1), BASE + "opening/at"),
						new Region(rectangle(2, 0, 2.75, 1), BASE + "opening/above")),
				List.of(), List.of(new Reveal(new BigDecimal("0.2"), BASE + "reveal/1")));
		var physicalProfile = QtoMeasurementProfile.builtIn("physical-v1");
		var physical = QtoRoomFacingSurface.measure(topology, input, physicalProfile);
		var finish = QtoRoomFacingSurface.measure(topology, input,
				QtoMeasurementProfile.builtIn("illustrative-finish-v1"));
		assertEquals(0, physical.openingDeductionSquareMetres().compareTo(new BigDecimal("1.5")));
		assertEquals(0, physical.netSquareMetres().compareTo(new BigDecimal("28.7")));
		assertEquals(0, finish.openingDeductionSquareMetres().compareTo(new BigDecimal("1.25")));
		assertEquals(0, finish.netSquareMetres().compareTo(new BigDecimal("28.75")));
		assertEquals(List.of(BASE + "opening/below"), finish.excludedOpeningIris());
		assertEquals(physical.patchIri(), finish.patchIri());
		assertNotEquals(physical.observationIri(), finish.observationIri());
		assertThrows(IllegalArgumentException.class, () -> QtoRoomFacingSurface.aggregateByRoom(
				List.of(physical, finish), ROOM_A, REVISION));
		var revisedRule = new QtoMeasurementProfile(physicalProfile.id(), "1.0.1",
				physicalProfile.illustrative(), physicalProfile.quantityDefinition(), physicalProfile.unitIri(),
				physicalProfile.applicableIfcClasses(), new BigDecimal("0.5"),
				QtoMeasurementProfile.OpeningComparator.GREATER_OR_EQUAL,
				physicalProfile.revealTreatment(), physicalProfile.allocation(),
				physicalProfile.sourcePrecedence(), physicalProfile.tolerance(),
				physicalProfile.displayDecimals());
		var changedVersion = QtoRoomFacingSurface.measure(topology, input, revisedRule);
		assertEquals(physical.patchIri(), changedVersion.patchIri());
		assertNotEquals(physical.observationIri(), changedVersion.observationIri());
		assertThrows(IllegalArgumentException.class, () -> QtoRoomFacingSurface.aggregateByRoom(
				List.of(physical, changedVersion), ROOM_A, REVISION));
	}

	@Test
	void rejectsUnlinkedBoundaryAndInvalidPatchWithoutInventingZero() {
		Model topology = ModelFactory.createDefaultModel();
		topology.createResource(ROOM_A).addProperty(RDF.type, BOT.space);
		topology.createResource(WALL).addProperty(RDF.type, BOT.element)
				.addProperty(RDF.type, topology.createResource(BASE + "classes/Wall"));
		Input input = input(ROOM_A, BOUNDARY_A, Side.SIDE_A, rectangle(0, 0, 10, 3),
				List.of(), List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> QtoRoomFacingSurface.measure(topology, input));
		assertNull(QtoRoomFacingSurface.aggregateByRoom(List.of(), ROOM_A, REVISION).squareMetres());
		Polygon bowtie = geometry.createPolygon(new Coordinate[] {
				new Coordinate(0, 0), new Coordinate(2, 2), new Coordinate(0, 2),
				new Coordinate(2, 0), new Coordinate(0, 0) });
		assertThrows(IllegalArgumentException.class, () -> input(ROOM_A, BOUNDARY_A,
				Side.SIDE_A, bowtie, List.of(), List.of(), List.of()));
	}

	private void boundary(Model topology, String iri, String room) {
		topology.createResource(room).addProperty(RDF.type, BOT.space);
		topology.createResource(WALL).addProperty(RDF.type, BOT.element)
				.addProperty(RDF.type, topology.createResource(BASE + "classes/Wall"));
		topology.createResource(iri).addProperty(RDF.type, BOT.bot_interface)
				.addProperty(BOT.bot_interfaceOf, topology.createResource(room))
				.addProperty(BOT.bot_interfaceOf, topology.createResource(WALL));
	}

	private Input input(String room, String boundary, Side side, Polygon patch,
			List<Region> openings, List<Region> contacts, List<Reveal> reveals) {
		return new Input(MODEL, REVISION, room, WALL, boundary, side, "face-1", patch,
				UnitResolver.QUDT_UNIT + "M", openings, contacts, reveals);
	}

	private Polygon rectangle(double x1, double y1, double x2, double y2) {
		return geometry.createPolygon(new Coordinate[] { new Coordinate(x1, y1),
				new Coordinate(x2, y1), new Coordinate(x2, y2), new Coordinate(x1, y2),
				new Coordinate(x1, y1) });
	}
}
