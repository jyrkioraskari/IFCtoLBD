package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QtoItemizedCsvTest {
	@TempDir Path temp;

	@Test
	void writesSummaryContributorsAndExclusionsWithoutReplacingExistingFile() throws Exception {
		var report = new QtoStoreyMaterialVolume.Report("https://example.test/storey/1",
				"https://example.test/material/concrete", "https://example.test/revision/1",
				new BigDecimal("11.2"), 3, 2,
				List.of(new QtoStoreyMaterialVolume.Contributor("https://example.test/wall/1",
						"https://example.test/qto/1", new BigDecimal("5.6")),
						new QtoStoreyMaterialVolume.Contributor("https://example.test/wall/2",
						"https://example.test/qto/2", new BigDecimal("5.6"))),
				List.of(new QtoStoreyMaterialVolume.Exclusion("https://example.test/wall/3", "MISSING_NET_VOLUME")));
		Path output = temp.resolve("items.csv");
		QtoItemizedCsv.writeNew(report, output);
		String csv = Files.readString(output);
		assertEquals(5, csv.split("\\r\\n").length);
		assertTrue(csv.contains("\"summary\",\"https://example.test/storey/1\""));
		assertTrue(csv.contains("\"11.2\",\"declared_subtotal\",\"3\",\"2\""));
		assertTrue(csv.contains("\"5.6\",\"included\""));
		assertTrue(csv.contains("\"MISSING_NET_VOLUME\""));
		assertThrows(java.nio.file.FileAlreadyExistsException.class,
				() -> QtoItemizedCsv.writeNew(report, output));
		assertEquals(csv, Files.readString(output));
	}

	@Test
	void protectsSpreadsheetTextAndPreservesMissingSubtotal() {
		var report = new QtoStoreyMaterialVolume.Report("=HYPERLINK(\"x\")", "+material",
				"-revision", null, 1, 0, List.of(),
				List.of(new QtoStoreyMaterialVolume.Exclusion("@wall", " MISSING")));
		String csv = QtoItemizedCsv.render(report);
		assertTrue(csv.contains("\"'=HYPERLINK(\"\"x\"\")\""));
		assertTrue(csv.contains("\"'+material\""));
		assertTrue(csv.contains("\"'-revision\""));
		assertTrue(csv.contains("\"'@wall\""));
		assertTrue(csv.contains("\"' MISSING\""));
		assertTrue(csv.contains("\"\",\"declared_subtotal\""));
	}
}
