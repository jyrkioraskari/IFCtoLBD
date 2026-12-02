package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;

import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.BSDD;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;
import org.linkedbuildingdata.ifc2lbd.namespace.OPM;

class ModelQuestionServiceTest {
	@Test void countsDistinctDoorsAndPagesRecordedClaims() {
		Model model = ModelFactory.createDefaultModel();
		try {
			Resource storey = model.createResource("https://example.test/storey").addProperty(RDF.type, BOT.storey)
					.addLiteral(IFCtoLBDMapping.ifcGlobalId, "STOREY");
			Resource space = model.createResource("https://example.test/space");
			storey.addProperty(BOT.hasSpace, space);
			for (int i = 0; i < 2; i++) {
				Resource door = model.createResource("https://example.test/door" + i)
						.addProperty(RDF.type, BOT.element)
						.addProperty(RDF.type, model.createResource("https://example.test/Door"))
						.addLiteral(IFCtoLBDMapping.ifcGlobalId, "DOOR" + i);
				storey.addProperty(BOT.containsElement, door);
				space.addProperty(BOT.adjacentElement, door);
				Resource set = model.createResource("https://example.test/set" + i)
						.addLiteral(org.apache.jena.vocabulary.RDFS.label, "Pset_DoorCommon");
				door.addProperty(BSDD.hasPropertySet, set);
				Resource property = model.createResource("https://example.test/property" + i)
						.addLiteral(model.createProperty("https://w3id.org/ifctolbd/evidence#sourcePath"),
								"Pset_DoorCommon.FireRating");
				set.addProperty(BSDD.containsProperty, property);
				property.addProperty(OPM.hasPropertyState,
						model.createResource("https://example.test/state" + i).addProperty(OPM.value,
								model.createTypedLiteral(i == 0 ? "EI30" : "EI60", XSDDatatype.XSDstring)));
			}
			ModelQuestionService service = new ModelQuestionService(model);
			assertEquals(2, service.countByStorey("STOREY", "Door").count());
			var first = service.filterByProperty("STOREY", "Door", "Pset_DoorCommon", "FireRating", 0, 1);
			assertEquals(2, first.total());
			assertTrue(first.truncated());
			assertEquals("EI30", first.elements().get(0).claims().get(0).lexicalValue());
			assertEquals("DOOR1", service.filterByProperty("STOREY", "Door", "Pset_DoorCommon",
					"FireRating", 1, 1).elements().get(0).identity().ifcGuid());
			assertEquals("empty", service.filterByProperty("STOREY", "Door", "Pset_DoorCommon",
					"Missing", 0, 10).status());
		} finally { model.close(); }
	}

	@Test void retainsConflictingClaimsAndDeclaredQuantityUnit() {
		Model model = ModelFactory.createDefaultModel();
		try {
			Resource storey = model.createResource("https://example.test/storey")
					.addProperty(RDF.type, BOT.storey);
			Resource door = model.createResource("https://example.test/door")
					.addProperty(RDF.type, BOT.element)
					.addProperty(RDF.type, model.createResource("https://example.test/Door"));
			storey.addProperty(BOT.containsElement, door);
			for (String value : new String[] { "EI30", "EI60" }) {
				Resource set = model.createResource("https://example.test/set" + value)
						.addLiteral(org.apache.jena.vocabulary.RDFS.label, "Pset_DoorCommon");
				Resource property = model.createResource("https://example.test/property" + value)
						.addLiteral(model.createProperty("https://w3id.org/ifctolbd/evidence#sourcePath"),
								"Pset_DoorCommon.FireRating")
						.addLiteral(model.createProperty("https://w3id.org/ifctolbd/evidence#sourceKind"),
								value.equals("EI30") ? "occurrence" : "type");
				door.addProperty(BSDD.hasPropertySet, set);
				set.addProperty(BSDD.containsProperty, property);
				property.addProperty(OPM.hasPropertyState, model.createResource("https://example.test/state" + value)
						.addProperty(OPM.value, value));
			}
			Resource quantitySet = model.createResource("https://example.test/qset")
					.addLiteral(org.apache.jena.vocabulary.RDFS.label, "Qto_DoorBaseQuantities");
			Resource quantity = model.createResource("https://example.test/height")
					.addLiteral(model.createProperty("https://w3id.org/ifctolbd/evidence#sourcePath"),
							"Qto_DoorBaseQuantities.Height")
					.addLiteral(model.createProperty("https://w3id.org/ifctolbd/evidence#sourceKind"), "quantity")
					.addProperty(model.createProperty("http://qudt.org/schema/qudt/unit"),
							model.createResource("http://qudt.org/vocab/unit/M"))
					.addProperty(OPM.value, model.createTypedLiteral("2.1", XSDDatatype.XSDdecimal));
			door.addProperty(BSDD.hasPropertySet, quantitySet);
			quantitySet.addProperty(BSDD.containsProperty, quantity);
			var service = new ModelQuestionService(model);
			var result = service.filterByProperty(storey.getURI(), "Door", "Pset_DoorCommon", "FireRating", 0, 10);
			assertEquals(1, result.total());
			assertEquals(2, result.elements().get(0).claims().size());
			assertEquals("occurrence", result.elements().get(0).claims().get(0).sourceKind());
			assertEquals("type", result.elements().get(0).claims().get(1).sourceKind());
			assertEquals("occurrence", result.elements().get(0).claims().get(0).assignmentOrigin());
			assertEquals("type", result.elements().get(0).claims().get(1).assignmentOrigin());
			assertEquals("http://qudt.org/vocab/unit/M", service.quantities(door.getURI(),
					"Qto_DoorBaseQuantities", "Height", 0, 10).elements().get(0).claims().get(0).unit());
		} finally { model.close(); }
	}
}
