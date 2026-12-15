package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Captures the existing named graphs before optional QTO is introduced. */
@Tag("integration")
class QtoLegacyCharacterizationTest {
	@Test
	void defaultConversionRetainsItsLegacyDataset() throws Exception {
		String input = Path.of(getClass().getResource("/spatial-export.ifc").toURI()).toString();
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.com/qto-baseline/");
				ConversionResult result = converter.convert(new ConversionRequest(input, ConversionProfiles.CORE))) {
			assertTrue(result.getModel().size() > 0);
			assertTrue(result.getProductModel().size() > 0);
			String baseline = System.getenv("QTO_BASELINE_FILE");
			if (baseline == null || baseline.isBlank())
				baseline = Path.of(getClass().getResource("/qto/legacy-spatial-export-core.trig").toURI()).toString();
			var expected = RDFDataMgr.loadDataset(baseline);
			try {
				assertTrue(result.getDataset().getDefaultModel().isIsomorphicWith(expected.getDefaultModel()));
				var actualNames = new java.util.HashSet<String>();
				var expectedNames = new java.util.HashSet<String>();
				result.getDataset().listNames().forEachRemaining(name -> {
					if (!result.getDataset().getNamedModel(name).isEmpty()) actualNames.add(name);
				});
				expected.listNames().forEachRemaining(expectedNames::add);
				assertEquals(expectedNames, actualNames);
				for (String name : expectedNames) {
					var actualGraph = org.apache.jena.rdf.model.ModelFactory.createDefaultModel()
							.add(result.getDataset().getNamedModel(name));
					var expectedGraph = org.apache.jena.rdf.model.ModelFactory.createDefaultModel()
							.add(expected.getNamedModel(name));
					try {
						if (name.endsWith(":graph:manifest")) {
							var generatedAt = actualGraph.createProperty("http://www.w3.org/ns/prov#generatedAtTime");
							actualGraph.removeAll(null, generatedAt, null);
							expectedGraph.removeAll(null, generatedAt, null);
						}
						assertTrue(actualGraph.isIsomorphicWith(expectedGraph), name);
					} finally {
						actualGraph.close();
						expectedGraph.close();
					}
				}
			} finally {
				expected.close();
			}
			String capture = System.getenv("QTO_BASELINE_DIR");
			if (capture != null && !capture.isBlank()) {
				Path output = Path.of(capture, "spatial-export-core.trig");
				Files.createDirectories(output.getParent());
				try (var stream = Files.newOutputStream(output)) {
					RDFDataMgr.write(stream, result.getDataset(), RDFFormat.TRIG_PRETTY);
				}
			}
		}
	}
}
