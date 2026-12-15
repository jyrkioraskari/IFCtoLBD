package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;

class QtoObservationReconcilerTest {
	private static final String BASE = "https://example.test/";
	private static final QtoReconciler.Tolerance ONE_PERCENT = new QtoReconciler.Tolerance(
			BigDecimal.ZERO, new BigDecimal("0.01"));

	@Test
	void reconcilesRdfObservationsWithoutReplacingEitherValue() {
		Model quantities = ModelFactory.createDefaultModel();
		Resource declared = volume(quantities, "declared", "5.88", "net-verified");
		Resource geometry = volume(quantities, "geometry", "5.6", "net-verified");
		long originalSize = quantities.size();
		var comparison = QtoObservationReconciler.compare(quantities, declared.getURI(),
				geometry.getURI(), ONE_PERCENT);
		assertEquals("REVIEW_DIFFERENCE", comparison.code());
		assertEquals(0, comparison.absoluteDifference().compareTo(new BigDecimal("0.28")));
		assertEquals(0, comparison.relativeDifference().compareTo(new BigDecimal("0.05")));
		assertEquals(0, comparison.threshold().compareTo(new BigDecimal("0.056")));
		assertEquals(geometry.getURI(), comparison.referenceObservationIri());
		assertEquals(originalSize, quantities.size());
	}

	@Test
	void requiresComparableOpeningTreatmentAndValidEvidence() {
		Model quantities = ModelFactory.createDefaultModel();
		Resource declared = volume(quantities, "declared", "5.88", "net-verified");
		Resource geometry = volume(quantities, "geometry", "5.6", "backend-default-unverified");
		var unverified = QtoObservationReconciler.compare(quantities, declared.getURI(),
				geometry.getURI(), ONE_PERCENT);
		assertEquals("INCOMPARABLE", unverified.code());
		assertEquals("REFERENCE_UNVERIFIED_OPENING_TREATMENT", unverified.reason());
		geometry.removeAll(quantities.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"));
		geometry.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"), "gross");
		var gross = QtoObservationReconciler.compare(quantities, declared.getURI(),
				geometry.getURI(), ONE_PERCENT);
		assertEquals("DIFFERENT_OPENING_TREATMENT", gross.reason());
	}

	@Test
	void zeroReferenceHasUndefinedRelativeDifference() {
		Model quantities = ModelFactory.createDefaultModel();
		Resource declared = volume(quantities, "declared", "0.01", "net-verified");
		Resource geometry = volume(quantities, "geometry", "0", "net-verified");
		var tolerance = new QtoReconciler.Tolerance(new BigDecimal("0.02"), new BigDecimal("0.01"));
		var comparison = QtoObservationReconciler.compare(quantities, declared.getURI(),
				geometry.getURI(), tolerance);
		assertEquals("WITHIN_TOLERANCE", comparison.code());
		assertEquals("ZERO_REFERENCE_RELATIVE_UNDEFINED", comparison.reason());
		assertNull(comparison.relativeDifference());
	}

	private static Resource volume(Model model, String id, String value, String opening) {
		Resource observation = model.createResource(BASE + "qto/" + id);
		observation.addProperty(RDF.type, model.createResource(QtoDeclaredQuantities.NS + "Observation"));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "subject"),
				model.createResource(BASE + "wall/1"));
		observation.addProperty(model.createProperty(QtoDeclaredQuantities.NS + "revision"),
				model.createResource(BASE + "revisions/1"));
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "quantityKind"), "Volume");
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "name"), "NetVolume");
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "scope"), "whole-element");
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "openingTreatment"), opening);
		observation.addProperty(model.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
				model.createResource(UnitResolver.QUDT_UNIT + "M3"));
		observation.addLiteral(model.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"),
				new BigDecimal(value));
		return observation;
	}
}
