package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class QtoReconcilerTest {
	private static final String UNIT = UnitResolver.QUDT_UNIT + "M3";
	private static final QtoReconciler.Tolerance ONE_PERCENT =
			new QtoReconciler.Tolerance(BigDecimal.ZERO, new BigDecimal("0.01"));

	@Test
	void flagsFivePercentDifferenceAgainstNamedGeometryReference() {
		var comparison = QtoReconciler.compare(candidate("declared", "5.88"),
				candidate("geometry", "5.6"), ONE_PERCENT);
		assertEquals("REVIEW_DIFFERENCE", comparison.code());
		assertEquals(0, comparison.absoluteDifference().compareTo(new BigDecimal("0.28")));
		assertEquals(0, comparison.relativeDifference().compareTo(new BigDecimal("0.05")));
		assertEquals("geometry", comparison.referenceObservationIri());
	}

	@Test
	void usesAbsoluteToleranceWhenReferenceIsZero() {
		var comparison = QtoReconciler.compare(candidate("declared", "0.01"),
				candidate("geometry", "0"),
				new QtoReconciler.Tolerance(new BigDecimal("0.02"), new BigDecimal("0.01")));
		assertEquals("WITHIN_TOLERANCE", comparison.code());
		assertEquals("ZERO_REFERENCE_RELATIVE_UNDEFINED", comparison.reason());
		assertNull(comparison.relativeDifference());
	}

	@Test
	void explainsIncomparableScopeAndOpeningTreatment() {
		var reference = candidate("geometry", "5.6");
		var gross = new QtoReconciler.Candidate("declared", "wall", "revision", "Volume",
				"GrossVolume", "whole-element", "gross", UNIT, new BigDecimal("6"));
		assertEquals("DIFFERENT_DEFINITION", QtoReconciler.compare(gross, reference, ONE_PERCENT).reason());
		var differentOpening = new QtoReconciler.Candidate("declared", "wall", "revision", "Volume",
				"NetVolume", "whole-element", "unknown", UNIT, new BigDecimal("5.6"));
		assertEquals("DIFFERENT_OPENING_TREATMENT",
				QtoReconciler.compare(differentOpening, reference, ONE_PERCENT).reason());
	}

	private static QtoReconciler.Candidate candidate(String id, String value) {
		return new QtoReconciler.Candidate(id, "wall", "revision", "Volume", "NetVolume",
				"whole-element", "net", UNIT, new BigDecimal(value));
	}
}
