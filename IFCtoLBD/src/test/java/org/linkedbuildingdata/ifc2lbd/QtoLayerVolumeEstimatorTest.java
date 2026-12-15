package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.QtoLayerVolumeEstimator.AreaEvidence;
import org.linkedbuildingdata.ifc2lbd.QtoLayerVolumeEstimator.ExtentKind;
import org.linkedbuildingdata.ifc2lbd.namespace.BMO;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

class QtoLayerVolumeEstimatorTest {
	private static final String BASE = "https://example.test/";
	private static final String MODEL = BASE + "model/1";
	private static final String REVISION = MODEL + "/revisions/1";
	private static final String ELEMENT = BASE + "wall/1";
	private static final String MEMBERSHIP_1 = BASE + "membership/1";
	private static final String MEMBERSHIP_2 = BASE + "membership/2";

	@Test
	void keepsLayerAreaSeparateFromHostAreaAlternative() {
		Model structure = ModelFactory.createDefaultModel();
		Model properties = ModelFactory.createDefaultModel();
		layer(structure, properties, MEMBERSHIP_1, 1, "0.013", "M");
		var layer = QtoLayerVolumeEstimator.estimate(structure, properties, MODEL, REVISION,
				ELEMENT, MEMBERSHIP_1, new AreaEvidence(new BigDecimal("25"), BASE + "extent/board",
						ExtentKind.LAYER_SPECIFIC));
		var host = QtoLayerVolumeEstimator.estimate(structure, properties, MODEL, REVISION,
				ELEMENT, MEMBERSHIP_1, new AreaEvidence(new BigDecimal("30"), BASE + "extent/host",
						ExtentKind.HOST_AREA));
		assertEquals(0, layer.cubicMetres().compareTo(new BigDecimal("0.325")));
		assertEquals(0, host.cubicMetres().compareTo(new BigDecimal("0.390")));
		assertNotEquals(layer.observationIri(), host.observationIri());
		assertTrue(host.assumption().contains("Host area"));
		Model output = layer.toModel();
		try {
			assertTrue(output.contains(output.createResource(layer.layerOccurrenceIri()),
					org.apache.jena.vocabulary.RDF.type,
					output.createResource(QtoDeclaredQuantities.NS + "LayerOccurrence")));
			assertTrue(output.contains(output.createResource(layer.observationIri()),
					output.createProperty(QtoDeclaredQuantities.NS + "material"),
					output.createResource(BASE + "material/board")));
			assertTrue(output.contains(output.createResource(layer.observationIri()),
					output.createProperty("http://www.w3.org/ns/prov#wasDerivedFrom"),
					output.createResource(BASE + "extent/board")));
		} finally { output.close(); }
	}

	@Test
	void repeatedMaterialLayersRemainSeparateOccurrences() {
		Model structure = ModelFactory.createDefaultModel();
		Model properties = ModelFactory.createDefaultModel();
		layer(structure, properties, MEMBERSHIP_1, 1, "0.013", "M");
		layer(structure, properties, MEMBERSHIP_2, 2, "0.020", "M");
		var extent = new AreaEvidence(new BigDecimal("25"), BASE + "extent/board", ExtentKind.LAYER_SPECIFIC);
		var first = QtoLayerVolumeEstimator.estimate(structure, properties, MODEL, REVISION,
				ELEMENT, MEMBERSHIP_1, extent);
		var second = QtoLayerVolumeEstimator.estimate(structure, properties, MODEL, REVISION,
				ELEMENT, MEMBERSHIP_2, extent);
		assertEquals(first.materialIri(), second.materialIri());
		assertNotEquals(first.layerOccurrenceIri(), second.layerOccurrenceIri());
		assertEquals(0, second.cubicMetres().compareTo(new BigDecimal("0.500")));
		assertEquals(2, second.order());
	}

	@Test
	void rejectsUnknownThicknessUnitAndNegativeArea() {
		Model structure = ModelFactory.createDefaultModel();
		Model properties = ModelFactory.createDefaultModel();
		layer(structure, properties, MEMBERSHIP_1, 1, "13", "MilliM");
		var extent = new AreaEvidence(new BigDecimal("25"), BASE + "extent/board", ExtentKind.LAYER_SPECIFIC);
		assertThrows(IllegalArgumentException.class, () -> QtoLayerVolumeEstimator.estimate(
				structure, properties, MODEL, REVISION, ELEMENT, MEMBERSHIP_1, extent));
		assertThrows(IllegalArgumentException.class, () -> new AreaEvidence(new BigDecimal("-1"),
				BASE + "extent/board", ExtentKind.LAYER_SPECIFIC));
	}

	private static void layer(Model structure, Model properties, String membershipIri,
			int order, String thickness, String unit) {
		Resource element = structure.createResource(ELEMENT);
		Resource assignment = structure.createResource(BASE + "assignment/1");
		Resource layerSet = structure.createResource(BASE + "layer-set/1");
		Resource membership = structure.createResource(membershipIri);
		Resource layer = structure.createResource(membershipIri + "/layer");
		element.addProperty(IFCtoLBDMapping.materialAssignment, assignment);
		assignment.addProperty(IFCtoLBDMapping.assignedMaterialDefinition, layerSet);
		layerSet.addProperty(IFCtoLBDMapping.layerMembership, membership);
		membership.addProperty(IFCtoLBDMapping.layer, layer)
				.addLiteral(IFCtoLBDMapping.position, order);
		layer.addProperty(BMO.hasMaterial, structure.createResource(BASE + "material/board"));
		Resource thicknessEvidence = properties.createResource(membershipIri + "/thickness");
		properties.createResource(layer.getURI())
				.addLiteral(BMO.hasThickness, new BigDecimal(thickness))
				.addProperty(IFCtoLBDMapping.thicknessQuantity, thicknessEvidence);
		thicknessEvidence.addLiteral(properties.createProperty(UnitResolver.QUDT_SCHEMA + "numericValue"),
				new BigDecimal(thickness));
		thicknessEvidence.addProperty(properties.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
				properties.createResource(UnitResolver.QUDT_UNIT + unit));
	}
}
