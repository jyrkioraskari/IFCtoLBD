package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QtoMeasurementProfileTest {
	@TempDir Path temp;

	@Test
	void thresholdComparisonIsExplicitBelowAtAndAbove() {
		var physical = QtoMeasurementProfile.builtIn("physical-v1");
		var finish = QtoMeasurementProfile.builtIn("illustrative-finish-v1");
		assertFalse(physical.illustrative());
		assertTrue(finish.illustrative());
		assertFalse(finish.deductOpening(new BigDecimal("0.25")));
		assertTrue(finish.deductOpening(new BigDecimal("0.5")));
		assertTrue(finish.deductOpening(new BigDecimal("0.75")));
		assertTrue(physical.deductOpening(new BigDecimal("0.25")));
		assertFalse(physical.deductOpening(BigDecimal.ZERO));
	}

	@Test
	void localProfilesRejectUnknownOperationsAndFields() throws Exception {
		String original;
		try (var input = getClass().getResourceAsStream("/qto/profiles/illustrative-finish-v1.json")) {
			original = new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
		Path valid = temp.resolve("profile.json");
		Files.writeString(valid, original);
		assertEquals("illustrative-finish-v1", QtoMeasurementProfile.load(valid).id());
		String unknown = original.replace("\"displayDecimals\": 2", "\"displayDecimals\": 2, \"executeFormula\": true");
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> QtoMeasurementProfile.parse(unknown.getBytes(StandardCharsets.UTF_8)))
				.getMessage().contains("executeFormula"));
		String operation = original.replace("GREATER_OR_EQUAL", "EVALUATE_IFC_FORMULA");
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> QtoMeasurementProfile.parse(operation.getBytes(StandardCharsets.UTF_8)))
				.getMessage().contains("openingComparator"));
		String negative = original.replace("\"openingThresholdSquareMetres\": \"0.5\"",
				"\"openingThresholdSquareMetres\": \"-0.5\"");
		assertThrows(IllegalArgumentException.class,
				() -> QtoMeasurementProfile.parse(negative.getBytes(StandardCharsets.UTF_8)));
		String exponent = original.replace("\"openingThresholdSquareMetres\": \"0.5\"",
				"\"openingThresholdSquareMetres\": \"5e-1\"");
		assertThrows(IllegalArgumentException.class,
				() -> QtoMeasurementProfile.parse(exponent.getBytes(StandardCharsets.UTF_8)));
		String duplicate = original.replace("\"displayDecimals\": 2",
				"\"displayDecimals\": 2, \"displayDecimals\": 8");
		assertThrows(IllegalArgumentException.class,
				() -> QtoMeasurementProfile.parse(duplicate.getBytes(StandardCharsets.UTF_8)));
		Files.write(valid, new byte[64 * 1024 + 1]);
		assertThrows(IllegalArgumentException.class, () -> QtoMeasurementProfile.load(valid));
	}
}
