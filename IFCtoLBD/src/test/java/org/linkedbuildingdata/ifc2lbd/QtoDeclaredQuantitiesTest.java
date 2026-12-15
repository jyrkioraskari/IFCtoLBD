package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.file.Path;
import java.nio.file.Files;

import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

@Tag("integration")
class QtoDeclaredQuantitiesTest {
	@Test
	void preservesDeclaredSourceQuantityInSidecar() throws Exception {
		String input = Path.of(getClass().getResource("/spatial-export.ifc").toURI()).toString();
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.com/qto-baseline/")) {
			Model quantities = converter.extractDeclaredQuantities(
						new ConversionRequest(input, ConversionProfiles.CORE),
						"https://example.com/model/a", "https://example.com/model/a/revision/1");
			var observations = quantities.listResourcesWithProperty(RDF.type,
					quantities.createResource(QtoDeclaredQuantities.NS + "Observation")).toList();
			assertEquals(1, observations.size());
			Resource length = observations.get(0);
			assertEquals("Length", length.getProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "name")).getString());
			assertEquals("2.5", length.getProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "rawValue"))
					.getLiteral().getLexicalForm());
			assertTrue(length.hasProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "sourceQuantity")));
			var query = QueryFactory.create(Files.readString(Path.of("..", "examples", "quantity-takeoff",
					"declared-quantities.rq")));
			try (var execution = QueryExecutionFactory.create(query, quantities)) {
				var rows = execution.execSelect();
				assertTrue(rows.hasNext());
				assertEquals("2.5", rows.next().getLiteral("raw").getLexicalForm());
				assertTrue(!rows.hasNext());
			}
			quantities.close();
		}
	}

	@Test
	void keepsNestedCollisionsAndExplicitSquareMillimetres() {
		String ns = "https://example.test/ifc#";
		IfcOWL ifc = new IfcOWL(ns);
		Model source = ModelFactory.createDefaultModel();
		Resource owner = source.createResource("https://example.test/source/wall")
				.addProperty(RDF.type, source.createResource(ns + "IfcWall"));
		Resource set = source.createResource("https://example.test/source/set")
				.addProperty(RDF.type, source.createResource(ifc.getIfcElementQuantity()));
		Resource relation = source.createResource("https://example.test/source/relation");
		relation.addProperty(source.createProperty(ns + "relatingPropertyDefinition_IfcRelDefinesByProperties"), set);
		relation.addProperty(source.createProperty(ns + "relatedObjects_IfcRelDefinesByProperties"), owner);
		Resource parent = source.createResource("https://example.test/source/complex");
		set.addProperty(source.createProperty(ns + "quantities_IfcElementQuantity"), parent);
		Resource first = source.createResource("https://example.test/source/area-1");
		Resource second = source.createResource("https://example.test/source/area-2");
		parent.addProperty(source.createProperty(ns + "hasQuantities_IfcPhysicalComplexQuantity"), first);
		parent.addProperty(source.createProperty(ns + "hasQuantities_IfcPhysicalComplexQuantity"), second);
		Resource explicit = source.createResource("https://example.test/source/mm2")
				.addProperty(ifc.getUnitType_IfcNamedUnit(), source.createResource(ns + "AREAUNIT"))
				.addProperty(ifc.getPrefix_IfcSIUnit(), source.createResource(ns + "MILLI"))
				.addProperty(ifc.getName_IfcSIUnit(), source.createResource(ns + "SQUARE_METRE"));
		for (Resource quantity : java.util.List.of(first, second)) {
			quantity.addProperty(RDF.type, source.createResource(ns + "IfcQuantityArea"));
			quantity.addProperty(source.createProperty(ns + "name_IfcPhysicalQuantity"),
					source.createResource().addLiteral(source.createProperty("https://w3id.org/express#hasString"), "Face Area"));
			quantity.addProperty(source.createProperty(ns + "unit_IfcPhysicalSimpleQuantity"), explicit);
			quantity.addProperty(source.createProperty(ns + "areaValue_IfcQuantityArea"),
					source.createResource().addProperty(RDF.type, source.createResource(ns + "IfcAreaMeasure"))
							.addLiteral(source.createProperty("https://w3id.org/express#hasDouble"), 1_000_000.0));
		}
		Model output = QtoDeclaredQuantities.extract(source, ifc,
				java.util.Map.of(owner, source.createResource("https://example.test/lbd/wall")),
				"https://example.test/model", "https://example.test/revision/1");
		var observations = output.listResourcesWithProperty(RDF.type,
				output.createResource(QtoDeclaredQuantities.NS + "Observation")).toList();
		assertEquals(3, observations.size());
		var leaves = observations.stream().filter(observation -> observation.hasProperty(
				output.createProperty(QtoDeclaredQuantities.NS + "rawValue"))).toList();
		assertEquals(2, leaves.size());
		assertNotEquals(leaves.get(0).getURI(), leaves.get(1).getURI());
		for (Resource leaf : leaves) {
			assertEquals(0, new java.math.BigDecimal(leaf.getProperty(
					output.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"))
					.getLiteral().getLexicalForm()).compareTo(java.math.BigDecimal.ONE));
			assertTrue(leaf.hasProperty(output.createProperty(QtoDeclaredQuantities.NS + "parentQuantity")));
		}
		Model repeated = QtoDeclaredQuantities.extract(source, ifc,
				java.util.Map.of(owner, source.createResource("https://example.test/lbd/wall")),
				"https://example.test/model", "https://example.test/revision/1");
		assertTrue(output.isIsomorphicWith(repeated));
		repeated.close();
		output.close();
		source.close();
	}
}
