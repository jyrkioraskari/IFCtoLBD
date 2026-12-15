package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Objects;

/** Compares equivalent quantity candidates without changing either observation. */
public final class QtoReconciler {
	public record Candidate(String observationIri, String subjectIri, String revisionIri,
			String quantityKind, String definition, String scope, String openingTreatment,
			String unitIri, BigDecimal value) {
		public Candidate {
			Objects.requireNonNull(observationIri, "observationIri");
			Objects.requireNonNull(subjectIri, "subjectIri");
			Objects.requireNonNull(revisionIri, "revisionIri");
			Objects.requireNonNull(quantityKind, "quantityKind");
			Objects.requireNonNull(definition, "definition");
			Objects.requireNonNull(scope, "scope");
			Objects.requireNonNull(openingTreatment, "openingTreatment");
			Objects.requireNonNull(unitIri, "unitIri");
			Objects.requireNonNull(value, "value");
		}
	}
	public record Tolerance(BigDecimal absolute, BigDecimal relative) {
		public Tolerance {
			Objects.requireNonNull(absolute, "absolute");
			Objects.requireNonNull(relative, "relative");
			if (absolute.signum() < 0 || relative.signum() < 0)
				throw new IllegalArgumentException("Tolerances must be nonnegative");
		}
	}
	public record Comparison(String code, String reason, BigDecimal absoluteDifference,
			BigDecimal relativeDifference, BigDecimal threshold, String referenceObservationIri) {
		public boolean comparable() { return !"INCOMPARABLE".equals(code); }
	}

	private QtoReconciler() { }

	/** The second candidate is the named reference for relative difference. */
	public static Comparison compare(Candidate candidate, Candidate reference, Tolerance tolerance) {
		Objects.requireNonNull(candidate, "candidate");
		Objects.requireNonNull(reference, "reference");
		Objects.requireNonNull(tolerance, "tolerance");
		String mismatch = mismatch(candidate, reference);
		if (mismatch != null)
			return new Comparison("INCOMPARABLE", mismatch, null, null, null, reference.observationIri());
		BigDecimal difference = candidate.value().subtract(reference.value()).abs();
		BigDecimal threshold = tolerance.absolute().max(tolerance.relative().multiply(reference.value().abs()));
		BigDecimal relative = reference.value().signum() == 0 ? null
				: difference.divide(reference.value().abs(), MathContext.DECIMAL128);
		String code = difference.compareTo(threshold) > 0 ? "REVIEW_DIFFERENCE" : "WITHIN_TOLERANCE";
		String reason = reference.value().signum() == 0 ? "ZERO_REFERENCE_RELATIVE_UNDEFINED" : null;
		return new Comparison(code, reason, difference, relative, threshold, reference.observationIri());
	}

	private static String mismatch(Candidate left, Candidate right) {
		if (!left.subjectIri().equals(right.subjectIri())) return "DIFFERENT_SUBJECT";
		if (!left.revisionIri().equals(right.revisionIri())) return "DIFFERENT_REVISION";
		if (!left.quantityKind().equals(right.quantityKind())) return "DIFFERENT_KIND";
		if (!left.definition().equals(right.definition())) return "DIFFERENT_DEFINITION";
		if (!left.scope().equals(right.scope())) return "DIFFERENT_SCOPE";
		if (!left.openingTreatment().equals(right.openingTreatment())) return "DIFFERENT_OPENING_TREATMENT";
		if (!left.unitIri().equals(right.unitIri())) return "DIFFERENT_UNIT";
		return null;
	}
}
