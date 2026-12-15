package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class QtoRevisionComparisonIntegrationTest {
	@TempDir Path temp;

	@Test
	void tracesRevisedDeclarationAcrossTwoRealConversions() throws Exception {
		Path original = Path.of(getClass().getResource("/qto/qto-storey-ifc4.ifc").toURI());
		Path revised = temp.resolve("qto-storey-revised.ifc");
		String oldText = Files.readString(original);
		String newText = oldText.replace("#30=IFCQUANTITYVOLUME('NetVolume',$,$,5.6,$);",
				"#30=IFCQUANTITYVOLUME('NetVolume',$,$,5.88,$);");
		assertTrue(!oldText.equals(newText));
		Files.writeString(revised, newText);
		String modelIri = "https://example.test/models/qto-storey";
		String oldRevision = modelIri + "/revisions/1";
		String newRevision = modelIri + "/revisions/2";
		try (ConversionSession oldSession = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter oldConverter = new IFCtoLBDConverter(oldSession, "https://example.test/lbd/");
				QtoConversionResult before = oldConverter.convertForQuantityTakeoff(
						new ConversionRequest(original.toString(), ConversionProfiles.MATERIALS_BMO)
								.withStableProjectIdentity("https://example.test/identity/"),
						modelIri, oldRevision, false);
				ConversionSession newSession = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter newConverter = new IFCtoLBDConverter(newSession, "https://example.test/lbd/");
				QtoConversionResult after = newConverter.convertForQuantityTakeoff(
						new ConversionRequest(revised.toString(), ConversionProfiles.MATERIALS_BMO)
								.withStableProjectIdentity("https://example.test/identity/"),
						modelIri, newRevision, false)) {
			var report = new QtoCalculationService(after).compareRevisions(before,
					modelIri, oldRevision, newRevision);
			assertEquals(1, report.changes().size());
			assertEquals("REVISED_DECLARATION", report.changes().getFirst().code());
			assertEquals("0.28", report.changes().getFirst().delta().stripTrailingZeros().toPlainString());
		}
	}
}
