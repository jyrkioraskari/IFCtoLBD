package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.List;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

class RoomConnectivityServiceTest {
	private static final String IFC = "https://example.test/ifc#";
	private static final String LBD = "https://example.test/lbd#";

	@Test void sameDoorAndOpeningConnectRoomsButSharedWallDoesNot() {
		Model source = ModelFactory.createDefaultModel();
		Model data = ModelFactory.createDefaultModel();
		try {
			IfcOWL ifc = new IfcOWL(IFC);
			Resource a = entity(source, "a", "IfcSpace"), b = entity(source, "b", "IfcSpace");
			Resource c = entity(source, "c", "IfcSpace");
			Resource door = entity(source, "door", "IfcDoor"), opening = entity(source, "opening", "IfcOpeningElement");
			Resource wall = entity(source, "wall", "IfcWall");
			Resource aa = data.createResource(LBD + "a").addProperty(RDF.type, BOT.space)
					.addLiteral(RDFS.label, "Room");
			Resource bb = data.createResource(LBD + "b").addProperty(RDF.type, BOT.space)
					.addLiteral(RDFS.label, "Room");
			Resource cc = data.createResource(LBD + "c").addProperty(RDF.type, BOT.space);
			Resource dd = data.createResource(LBD + "door").addProperty(RDF.type, BOT.element);
			Resource fill = entity(source, "fill", "IfcRelFillsElement");
			fill.addProperty(ifc.getProperty("relatingOpeningElement_IfcRelFillsElement"), opening)
					.addProperty(ifc.getProperty("relatedBuildingElement_IfcRelFillsElement"), door);
			boundary(source, ifc, "ba", a, opening);
			boundary(source, ifc, "bb", b, opening);
			boundary(source, ifc, "bw1", b, wall);
			boundary(source, ifc, "bw2", c, wall);
			var assessed = RoomConnectivityService.assess(source, ifc, data,
					Map.of(a, aa, b, bb, c, cc, door, dd));
			var route = assessed.route(aa.getURI(), bb.getURI());
			assertEquals("route", route.status());
			assertEquals(1, route.transitions().size());
			assertEquals("door", route.transitions().get(0).kind());
			assertTrue(route.transitions().get(0).evidence().contains(fill.toString()));
			assertTrue(assessed.graph().contains(null, RDF.type,
					assessed.graph().createResource("https://w3id.org/ifctolbd/connectivity#Transition")));
			assertEquals("no_route", assessed.route(aa.getURI(), cc.getURI()).status());
			assessed.close();
		} finally { source.close(); data.close(); }
	}

	@Test void distinctDeclaredLandingsConnectDifferentStoreys() {
		Model source = ModelFactory.createDefaultModel();
		Model data = ModelFactory.createDefaultModel();
		try {
			IfcOWL ifc = new IfcOWL(IFC);
			Resource a = entity(source, "lower", "IfcSpace"), b = entity(source, "upper", "IfcSpace");
			Resource stair = entity(source, "stair", "IfcStair");
			Resource lower = entity(source, "lowerLanding", "IfcSlab")
					.addProperty(ifc.getProperty("predefinedType_IfcSlab"), source.createResource(IFC + "LANDING"));
			Resource upper = entity(source, "upperLanding", "IfcSlab")
					.addProperty(ifc.getProperty("predefinedType_IfcSlab"), source.createResource(IFC + "LANDING"));
			entity(source, "aggregate", "IfcRelAggregates")
					.addProperty(ifc.getProperty("relatingObject_IfcRelDecomposes"), stair)
					.addProperty(ifc.getProperty("relatedObjects_IfcRelDecomposes"), lower)
					.addProperty(ifc.getProperty("relatedObjects_IfcRelDecomposes"), upper);
			boundary(source, ifc, "lowerBoundary", a, lower);
			boundary(source, ifc, "upperBoundary", b, upper);
			Resource aa = data.createResource(LBD + "lower").addProperty(RDF.type, BOT.space);
			Resource bb = data.createResource(LBD + "upper").addProperty(RDF.type, BOT.space);
			data.createResource(LBD + "floor0").addProperty(BOT.hasSpace, aa);
			data.createResource(LBD + "floor1").addProperty(BOT.hasSpace, bb);
			Resource ss = data.createResource(LBD + "stair").addProperty(RDF.type, BOT.element);
			var assessed = RoomConnectivityService.assess(source, ifc, data, Map.of(a, aa, b, bb, stair, ss));
			var route = assessed.route(aa.getURI(), bb.getURI());
			assertEquals("route", route.status());
			assertEquals("stair", route.transitions().get(0).kind());
			assertNotEquals(route.transitions().get(0).fromStorey(), route.transitions().get(0).toStorey());
			assessed.close();
		} finally { source.close(); data.close(); }
	}

	@Test void missingBoundaryEvidenceDoesNotBecomeNoRoute() {
		Model source = ModelFactory.createDefaultModel();
		Model data = ModelFactory.createDefaultModel();
		try {
			Resource a = entity(source, "a", "IfcSpace"), b = entity(source, "b", "IfcSpace");
			Resource aa = data.createResource(LBD + "a").addProperty(RDF.type, BOT.space);
			Resource bb = data.createResource(LBD + "b").addProperty(RDF.type, BOT.space);
			// Overlapping boxes, when present, are never accepted as a traversable edge.
			aa.addLiteral(data.createProperty(LBD + "bbox"), "0,0,10,10");
			bb.addLiteral(data.createProperty(LBD + "bbox"), "0,0,10,10");
			var assessed = RoomConnectivityService.assess(source, new IfcOWL(IFC), data, Map.of(a, aa, b, bb));
			assertEquals("incomplete_assessment", assessed.route(aa.getURI(), bb.getURI()).status());
			assessed.close();
		} finally { source.close(); data.close(); }
	}

	@Test void nativeSolidPredicateCanConfirmMissingDoorEndpoint() {
		Model source = ModelFactory.createDefaultModel();
		Model data = ModelFactory.createDefaultModel();
		try {
			IfcOWL ifc = new IfcOWL(IFC);
			Resource a = entity(source, "a", "IfcSpace"), b = entity(source, "b", "IfcSpace");
			Resource door = entity(source, "door", "IfcDoor");
			guid(source, ifc, a, "SPACE_A");
			guid(source, ifc, b, "SPACE_B");
			guid(source, ifc, door, "DOOR_1");
			boundary(source, ifc, "first", a, door);
			Resource aa = data.createResource(LBD + "a").addProperty(RDF.type, BOT.space);
			Resource bb = data.createResource(LBD + "b").addProperty(RDF.type, BOT.space);
			Resource dd = data.createResource(LBD + "door").addProperty(RDF.type, BOT.element);
			var match = new SpatialAreaAnalysis.Match("DOOR_1", "IfcDoor", "TOUCHING", null,
					null, 0.0, false);
			var geometry = new SpatialAreaAnalysis.Result(1.0, List.of(
					new SpatialAreaAnalysis.Area("SPACE_B", "IfcSpace", "Room", List.of(), List.of(), List.of(match))));
			var assessed = RoomConnectivityService.assess(source, ifc, data, Map.of(a, aa, b, bb, door, dd), geometry);
			var route = assessed.route(aa.getURI(), bb.getURI());
			assertEquals("route", route.status());
			assertEquals("declared_boundary_and_solid_contact", route.transitions().get(0).method());
			assertEquals(0.001, route.transitions().get(0).contactToleranceMetres());
			assertTrue(assessed.graph().contains(null,
					assessed.graph().createProperty("https://w3id.org/ifctolbd/connectivity#classification"),
					"TOUCHING"));
			assessed.close();
			var proximity = new SpatialAreaAnalysis.Result(1.0, List.of(
					new SpatialAreaAnalysis.Area("SPACE_B", "IfcSpace", "Room", List.of(), List.of(),
							List.of(new SpatialAreaAnalysis.Match("DOOR_1", "IfcDoor", "TOUCHING", null,
									null, 0.0005, true)))));
			var unconfirmed = RoomConnectivityService.assess(source, ifc, data,
					Map.of(a, aa, b, bb, door, dd), proximity);
			assertEquals("incomplete_assessment", unconfirmed.route(aa.getURI(), bb.getURI()).status());
			unconfirmed.close();
		} finally { source.close(); data.close(); }
	}

	private static void guid(Model model, IfcOWL ifc, Resource entity, String value) {
		entity.addProperty(ifc.getGuid(), model.createResource()
				.addLiteral(IfcOWL.Express.getHasString(), value));
	}

	private static Resource entity(Model model, String local, String type) {
		return model.createResource(IFC + local).addProperty(RDF.type, model.createResource(IFC + type));
	}
	private static void boundary(Model model, IfcOWL ifc, String id, Resource space, Resource element) {
		entity(model, id, "IfcRelSpaceBoundary")
				.addProperty(ifc.getProperty("relatingSpace_IfcRelSpaceBoundary"), space)
				.addProperty(ifc.getProperty("relatedBuildingElement_IfcRelSpaceBoundary"), element);
	}
}
