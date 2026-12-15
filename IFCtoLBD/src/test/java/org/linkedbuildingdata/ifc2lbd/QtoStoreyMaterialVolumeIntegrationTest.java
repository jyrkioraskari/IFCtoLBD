package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.QtoReadinessService.Profile;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

@Tag("integration")
class QtoStoreyMaterialVolumeIntegrationTest {
	@Test
	void tracesTwoConcreteWallsThroughRealConverter() throws Exception {
		String input = Path.of(getClass().getResource("/qto/qto-storey-ifc4.ifc").toURI()).toString();
		String modelIri = "https://example.test/models/qto-storey";
		String revisionIri = modelIri + "/revisions/1";
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.test/lbd/");
				QtoConversionResult result = converter.convertForQuantityTakeoff(
						new ConversionRequest(input, ConversionProfiles.MATERIALS_BMO),
						modelIri, revisionIri, false)) {
			var topology = result.getConversion().getModel();
			Resource storey = topology.listResourcesWithProperty(RDF.type, BOT.storey).next();
			Resource concrete = topology.listStatements(null, IFCtoLBDMapping.assignedMaterial,
					(org.apache.jena.rdf.model.RDFNode) null).next().getResource();
			QtoCalculationService service = new QtoCalculationService(result);
			var report = service.summarizeDeclaredMaterialVolume(storey.getURI(), concrete.getURI(), revisionIri);
			assertEquals("complete", result.getQtoStatus());
			assertNotNull(report.declaredSubtotalCubicMetres());
			assertEquals(0, report.declaredSubtotalCubicMetres().compareTo(new BigDecimal("11.2")));
			assertEquals(2, report.scopedElements());
			assertEquals(2, report.contributors().size());
			assertEquals(0, report.exclusions().size());
			var readiness = service.check(report.contributors().getFirst().elementIri(), revisionIri,
					Profile.MATERIAL_VOLUME);
			assertEquals(false, readiness.ready());
			assertEquals("HOST_VOLUME_NOT_MATERIAL_VOLUME", readiness.findings().getFirst().code());
			var combined = ModelFactory.createDefaultModel().add(topology).add(result.getQuantities());
			try {
				String sparql = Files.readString(Path.of("..", "examples", "quantity-takeoff",
						"concrete-by-storey-declared.rq"));
				try (var query = QueryExecutionFactory.create(QueryFactory.create(sparql), combined)) {
					var rows = query.execSelect();
					assertEquals(0, new BigDecimal(rows.next().getLiteral("declaredCubicMetres")
							.getLexicalForm()).compareTo(report.declaredSubtotalCubicMetres()));
				}
			} finally {
				combined.close();
			}
		}
	}
}
