package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.file.Path;

import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDFS;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.QtoLayerVolumeEstimator.AreaEvidence;
import org.linkedbuildingdata.ifc2lbd.QtoLayerVolumeEstimator.ExtentKind;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

@Tag("integration")
class QtoLayerVolumeEstimatorIntegrationTest {
	@Test
	void readsNormalizedLayerThicknessFromRealIfc4Conversion() throws Exception {
		String input = Path.of(getClass().getResource("/materials/materials-ifc4.ifc").toURI()).toString();
		String modelIri = "https://example.test/models/layers";
		String revisionIri = modelIri + "/revisions/1";
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.test/lbd/");
				QtoConversionResult result = converter.convertForQuantityTakeoff(
						new ConversionRequest(input, ConversionProfiles.MATERIALS_BMO),
						modelIri, revisionIri, false)) {
			var products = result.getConversion().getProductModel();
			Resource wall = products.listResourcesWithProperty(RDFS.label, "Ordered wall").next();
			Resource layerSet = wall.getPropertyResourceValue(IFCtoLBDMapping.materialAssignment)
					.getPropertyResourceValue(IFCtoLBDMapping.assignedMaterialDefinition);
			Resource first = layerSet.listProperties(IFCtoLBDMapping.layerMembership)
					.mapWith(statement -> statement.getResource())
					.filterKeep(membership -> membership.getProperty(IFCtoLBDMapping.position).getInt() == 1)
					.next();
			var service = new QtoCalculationService(result);
			var estimate = service.estimateLayerVolume(modelIri, revisionIri, wall.getURI(),
					first.getURI(), new AreaEvidence(new BigDecimal("25"),
							"https://example.test/areas/layer/1", ExtentKind.LAYER_SPECIFIC));
			assertEquals(0, estimate.thicknessMetres().compareTo(new BigDecimal("0.1")));
			assertEquals(0, estimate.cubicMetres().compareTo(new BigDecimal("2.5")));
			assertEquals(1, estimate.order());
		}
	}
}
