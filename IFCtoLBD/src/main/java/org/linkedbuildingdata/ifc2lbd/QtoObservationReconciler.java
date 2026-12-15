package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.net.URI;
import java.util.Objects;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;

/** Reads two sidecar observations and applies the strict candidate comparator. */
public final class QtoObservationReconciler {
	private static final String NS = QtoDeclaredQuantities.NS;
	private static final String QUDT_UNIT = UnitResolver.QUDT_SCHEMA + "unit";

	private QtoObservationReconciler() { }

	/** The second observation is the reference for relative difference. */
	public static QtoReconciler.Comparison compare(Model quantities, String candidateIri,
			String referenceIri, QtoReconciler.Tolerance tolerance) {
		Objects.requireNonNull(quantities, "quantities");
		Objects.requireNonNull(tolerance, "tolerance");
		requireIri(candidateIri, "candidateIri");
		requireIri(referenceIri, "referenceIri");
		if (candidateIri.equals(referenceIri)) return incomparable("SAME_OBSERVATION", referenceIri);
		Read candidate = read(quantities.createResource(candidateIri));
		if (candidate.reason != null) return incomparable("CANDIDATE_" + candidate.reason, referenceIri);
		Read reference = read(quantities.createResource(referenceIri));
		if (reference.reason != null) return incomparable("REFERENCE_" + reference.reason, referenceIri);
		return QtoReconciler.compare(candidate.value, reference.value, tolerance);
	}

	private record Read(QtoReconciler.Candidate value, String reason) { }

	private static Read read(Resource observation) {
		Model model = observation.getModel();
		if (!observation.hasProperty(RDF.type, model.createResource(NS + "Observation")))
			return new Read(null, "NOT_AN_OBSERVATION");
		if (observation.hasProperty(model.createProperty(NS + "diagnosticCode")))
			return new Read(null, "HAS_DIAGNOSTIC");
		String subject = iri(observation, NS + "subject");
		String revision = iri(observation, NS + "revision");
		String kind = literal(observation, NS + "quantityKind");
		String definition = literal(observation, NS + "name");
		String scope = literal(observation, NS + "scope");
		String opening = literal(observation, NS + "openingTreatment");
		String unit = iri(observation, QUDT_UNIT);
		String value = literal(observation, NS + "normalizedValue");
		if (subject == null) return new Read(null, "MISSING_SUBJECT");
		if (revision == null) return new Read(null, "MISSING_REVISION");
		if (kind == null) return new Read(null, "MISSING_KIND");
		if (definition == null) return new Read(null, "MISSING_DEFINITION");
		if (scope == null) return new Read(null, "MISSING_SCOPE");
		if (opening == null || opening.contains("unverified"))
			return new Read(null, "UNVERIFIED_OPENING_TREATMENT");
		if (unit == null) return new Read(null, "MISSING_UNIT");
		if (value == null) return new Read(null, "MISSING_VALUE");
		try {
			BigDecimal decimal = new BigDecimal(value);
			if (decimal.signum() < 0) return new Read(null, "NEGATIVE_VALUE");
			return new Read(new QtoReconciler.Candidate(observation.getURI(), subject, revision,
					kind, definition, scope, opening, unit, decimal), null);
		} catch (NumberFormatException invalid) {
			return new Read(null, "INVALID_VALUE");
		}
	}

	private static String iri(Resource resource, String propertyIri) {
		var statements = resource.listProperties(resource.getModel().createProperty(propertyIri)).toList();
		return statements.size() == 1 && statements.getFirst().getObject().isURIResource()
				? statements.getFirst().getResource().getURI() : null;
	}

	private static String literal(Resource resource, String propertyIri) {
		var statements = resource.listProperties(resource.getModel().createProperty(propertyIri)).toList();
		Statement statement = statements.size() == 1 ? statements.getFirst() : null;
		return statement != null && statement.getObject().isLiteral()
				? statement.getLiteral().getLexicalForm() : null;
	}

	private static QtoReconciler.Comparison incomparable(String reason, String referenceIri) {
		return new QtoReconciler.Comparison("INCOMPARABLE", reason, null, null, null, referenceIri);
	}

	private static void requireIri(String value, String name) {
		try {
			URI uri = URI.create(value);
			if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
					&& uri.getHost() != null) return;
		} catch (RuntimeException invalid) { }
		throw new IllegalArgumentException(name + " must be an absolute HTTP(S) IRI");
	}
}
