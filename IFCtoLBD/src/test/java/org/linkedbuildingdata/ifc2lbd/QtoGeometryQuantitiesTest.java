package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

import de.rwth_aachen.dc.lbd.TessellatedMesh;

class QtoGeometryQuantitiesTest {
	@Test
	void recordsMeasuredMeshAndOpeningAssumptionSeparately() {
		String ns = "https://example.test/ifc#";
		var ifc = new IfcOWL(ns);
		var source = ModelFactory.createDefaultModel();
		var wall = source.createResource("https://example.test/source/wall")
				.addProperty(RDF.type, source.createResource(ns + "IfcWall"));
		wall.addProperty(ifc.getGuid(), source.createResource()
				.addLiteral(IfcOWL.Express.getHasString(), "test-guid"));
		var mapped = source.createResource("https://example.test/lbd/wall");
		var output = QtoGeometryQuantities.extract(Map.of(wall, mapped), ifc,
				guid -> cube(guid), GeometryResult.Metadata.ifcOpenShellWorldMetres(),
				"https://example.test/model", "https://example.test/revision/1");
		var observation = output.listResourcesWithProperty(RDF.type,
				output.createResource(QtoDeclaredQuantities.NS + "Observation")).next();
		assertEquals(0, new BigDecimal(observation.getProperty(output.createProperty(
				QtoDeclaredQuantities.NS + "normalizedValue")).getLiteral().getLexicalForm())
				.compareTo(new BigDecimal("6")));
		assertTrue(observation.hasProperty(output.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"),
				"OPENING_TREATMENT_UNVERIFIED"));
		output.close();
		source.close();
	}

	private static TessellatedMesh cube(String guid) {
		double[] points = { 0, 0, 0, 1, 0, 0, 1, 2, 0, 0, 2, 0,
				0, 0, 3, 1, 0, 3, 1, 2, 3, 0, 2, 3 };
		int[] triangles = { 0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7,
				0, 1, 5, 0, 5, 4, 3, 7, 6, 3, 6, 2,
				0, 4, 7, 0, 7, 3, 1, 2, 6, 1, 6, 5 };
		return new TessellatedMesh(guid, points, null, triangles, List.of(), null,
				TessellatedMesh.identityTransform());
	}
}
