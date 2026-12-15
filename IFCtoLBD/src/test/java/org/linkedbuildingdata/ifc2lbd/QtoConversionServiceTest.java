package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class QtoConversionServiceTest {
	private static final String MODEL = "https://example.test/models/spatial";
	private static final String REVISION = MODEL + "/revisions/1";

	@Test
	void preservesLegacyResultWhenGeometryIsMissing() throws Exception {
		String input = Path.of(getClass().getResource("/spatial-export.ifc").toURI()).toString();
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.com/qto-baseline/");
				QtoConversionResult result = converter.convertForQuantityTakeoff(
						new ConversionRequest(input, ConversionProfiles.CORE), MODEL, REVISION, true)) {
			assertEquals("incomplete", result.getQtoStatus());
			assertTrue(result.getConversion().getProductModel().size() > 0);
			assertTrue(result.getQuantities().contains(null,
					result.getQuantities().createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"),
					"MISSING_GEOMETRY"));
			assertFalse(result.getConversion().getModel().contains(null,
					result.getConversion().getModel().createProperty(QtoDeclaredQuantities.NS + "diagnosticCode")));
		}
	}

	@Test
	void keepsLegacyResultWhenRequestedGeometryProviderFails() throws Exception {
		String input = Path.of(getClass().getResource("/spatial-export.ifc").toURI()).toString();
		GeometryProvider failing = new GeometryProvider() {
			@Override public String id() { return "failing-test"; }
			@Override public String version() { return "1"; }
			@Override public GeometryResult load(Path ignored) { throw new IllegalStateException("synthetic failure"); }
		};
		try (ConversionSession session = new ConversionSession(failing);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.com/qto-baseline/");
				QtoConversionResult result = converter.convertForQuantityTakeoff(
						new ConversionRequest(input, ConversionProfiles.CORE), MODEL, REVISION, true)) {
			assertEquals("failed", result.getQtoStatus());
			assertTrue(result.getConversion().getModel().size() > 0);
			assertTrue(result.getQuantities().contains(null,
					result.getQuantities().createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"),
					"QTO_GEOMETRY_LOAD_FAILED"));
		}
	}

	@Test
	void declaredOnlyNeverLoadsGeometry() throws Exception {
		String input = Path.of(getClass().getResource("/spatial-export.ifc").toURI()).toString();
		GeometryProvider forbidden = new GeometryProvider() {
			@Override public String id() { return "forbidden-test"; }
			@Override public String version() { return "1"; }
			@Override public GeometryResult load(Path ignored) {
				throw new AssertionError("Declared-only QTO must not load geometry");
			}
		};
		try (ConversionSession session = new ConversionSession(forbidden);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.com/qto-baseline/");
				QtoConversionResult result = converter.convertForQuantityTakeoff(
						new ConversionRequest(input, ConversionProfiles.CORE), MODEL, REVISION, false)) {
			assertEquals("complete", result.getQtoStatus());
			assertTrue(result.getQuantities().size() > 0);
		}
	}

	@Test
	void rejectsInvalidScopeBeforeConversion() {
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.com/qto-baseline/")) {
			assertThrows(IllegalArgumentException.class, () -> converter.convertForQuantityTakeoff(
					new ConversionRequest("missing.ifc", ConversionProfiles.CORE),
					"not a URI", REVISION, false));
		}
	}
}
