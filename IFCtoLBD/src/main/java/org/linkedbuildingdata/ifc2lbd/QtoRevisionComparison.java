package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;

/** Compares QTO sidecars with exact stable subject IRIs inside one model scope. */
public final class QtoRevisionComparison {
	private static final String NS = QtoDeclaredQuantities.NS;

	public record Change(String iri, String code, String subjectIri,
			String previousObservationIri, String currentObservationIri,
			BigDecimal previousValue, BigDecimal currentValue, BigDecimal delta,
			String reason) { }
	public record Report(String modelIri, String previousRevisionIri, String currentRevisionIri,
			List<Change> changes) {
		public Report { changes = List.copyOf(changes); }
		/** Detached comparison graph; caller owns the returned model. */
		public Model toModel() {
			Model output = ModelFactory.createDefaultModel();
			output.setNsPrefix("qto", NS);
			for (Change change : changes) {
				Resource resource = output.createResource(change.iri())
						.addProperty(RDF.type, output.createResource(NS + "RevisionChange"))
						.addProperty(output.createProperty(NS + "model"), output.createResource(modelIri))
						.addProperty(output.createProperty(NS + "previousRevision"),
								output.createResource(previousRevisionIri))
						.addProperty(output.createProperty(NS + "currentRevision"),
								output.createResource(currentRevisionIri))
						.addProperty(output.createProperty(NS + "subject"), output.createResource(change.subjectIri()))
						.addLiteral(output.createProperty(NS + "changeCode"), change.code())
						.addLiteral(output.createProperty(NS + "changeReason"), change.reason());
				if (change.previousObservationIri() != null)
					resource.addProperty(output.createProperty(NS + "previousObservation"),
							output.createResource(change.previousObservationIri()));
				if (change.currentObservationIri() != null)
					resource.addProperty(output.createProperty(NS + "currentObservation"),
							output.createResource(change.currentObservationIri()));
				if (change.previousValue() != null)
					resource.addLiteral(output.createProperty(NS + "previousValue"), change.previousValue());
				if (change.currentValue() != null)
					resource.addLiteral(output.createProperty(NS + "currentValue"), change.currentValue());
				if (change.delta() != null)
					resource.addLiteral(output.createProperty(NS + "delta"), change.delta());
			}
			return output;
		}
	}

	private record Observation(String iri, String subject, String key, String localKey, String globalId,
			String method, String kind, String scope, String openingTreatment,
			String profile, String profileVersion, String unit,
			String material, BigDecimal value) { }

	private QtoRevisionComparison() { }

	public static Report compare(Model previous, Model current, String modelIri,
			String previousRevisionIri, String currentRevisionIri) {
		Objects.requireNonNull(previous, "previous");
		Objects.requireNonNull(current, "current");
		requireIri(modelIri, "modelIri");
		requireIri(previousRevisionIri, "previousRevisionIri");
		requireIri(currentRevisionIri, "currentRevisionIri");
		if (previousRevisionIri.equals(currentRevisionIri))
			throw new IllegalArgumentException("Revision IRIs must differ");
		Map<String, List<Observation>> before = group(read(previous, modelIri, previousRevisionIri));
		Map<String, List<Observation>> after = group(read(current, modelIri, currentRevisionIri));
		Set<String> keys = new HashSet<>(before.keySet());
		keys.addAll(after.keySet());
		List<Change> changes = new ArrayList<>();
		Set<String> consumed = unresolvedChangedSubjects(modelIri, previousRevisionIri,
				currentRevisionIri, before, after, changes);
		for (String key : keys.stream().sorted().toList()) {
			if (consumed.contains(key)) continue;
			List<Observation> old = before.getOrDefault(key, List.of());
			List<Observation> now = after.getOrDefault(key, List.of());
			if (old.size() > 1 || now.size() > 1) {
				changes.add(change(modelIri, previousRevisionIri, currentRevisionIri,
						"UNRESOLVED_IDENTITY", !old.isEmpty() ? old.getFirst() : null,
						!now.isEmpty() ? now.getFirst() : null, null,
						"More than one observation has the same subject and definition key."));
				continue;
			}
			Observation left = old.isEmpty() ? null : old.getFirst();
			Observation right = now.isEmpty() ? null : now.getFirst();
			if (left == null) changes.add(change(modelIri, previousRevisionIri, currentRevisionIri,
					"ADDED", null, right, null, "Observation appears in the current revision."));
			else if (right == null) changes.add(change(modelIri, previousRevisionIri, currentRevisionIri,
					"REMOVED", left, null, null, "Observation is absent from the current revision."));
			else classify(modelIri, previousRevisionIri, currentRevisionIri, left, right, changes);
		}
		changes.sort(Comparator.comparing(Change::subjectIri).thenComparing(Change::code)
				.thenComparing(Change::iri));
		return new Report(modelIri, previousRevisionIri, currentRevisionIri, changes);
	}

	private static Set<String> unresolvedChangedSubjects(String modelIri, String oldRevision,
			String newRevision, Map<String, List<Observation>> before,
			Map<String, List<Observation>> after, List<Change> changes) {
		Map<String, List<Observation>> oldByGuid = new HashMap<>();
		Map<String, List<Observation>> newByGuid = new HashMap<>();
		for (var entry : before.entrySet()) if (!after.containsKey(entry.getKey()))
			for (Observation observation : entry.getValue()) if (observation.globalId != null)
				oldByGuid.computeIfAbsent(observation.globalId + "|" + observation.localKey,
						ignored -> new ArrayList<>()).add(observation);
		for (var entry : after.entrySet()) if (!before.containsKey(entry.getKey()))
			for (Observation observation : entry.getValue()) if (observation.globalId != null)
				newByGuid.computeIfAbsent(observation.globalId + "|" + observation.localKey,
						ignored -> new ArrayList<>()).add(observation);
		Set<String> consumed = new HashSet<>();
		for (String key : oldByGuid.keySet().stream().sorted().toList()) {
			List<Observation> old = oldByGuid.get(key);
			List<Observation> now = newByGuid.get(key);
			if (now == null) continue;
			old.forEach(observation -> consumed.add(observation.key));
			now.forEach(observation -> consumed.add(observation.key));
			changes.add(change(modelIri, oldRevision, newRevision, "UNRESOLVED_IDENTITY",
					old.getFirst(), now.getFirst(), null,
					"GlobalId matches within the model, but subject IRIs changed or are ambiguous."));
		}
		return consumed;
	}

	private static void classify(String modelIri, String oldRevision, String newRevision,
			Observation old, Observation now, List<Change> changes) {
		if (!Objects.equals(old.profile, now.profile)
				|| !Objects.equals(old.profileVersion, now.profileVersion)) {
			changes.add(change(modelIri, oldRevision, newRevision, "RULE_CHANGE", old, now, null,
					"Profile ID or version changed; value difference cannot be attributed to design."));
			return;
		}
		if (old.kind == null || !Objects.equals(old.kind, now.kind)) {
			changes.add(change(modelIri, oldRevision, newRevision, "INCOMPARABLE_KIND", old, now, null,
					"Quantity kinds differ or are missing."));
			return;
		}
		if (!Objects.equals(old.scope, now.scope)) {
			changes.add(change(modelIri, oldRevision, newRevision, "INCOMPARABLE_SCOPE", old, now, null,
					"Measurement scopes differ."));
			return;
		}
		if (("geometry-derived".equals(old.method) && (old.openingTreatment == null
					|| old.openingTreatment.contains("unverified")))
					|| !Objects.equals(old.openingTreatment, now.openingTreatment)) {
			changes.add(change(modelIri, oldRevision, newRevision, "INCOMPARABLE_OPENING_TREATMENT",
					old, now, null, "Opening treatments differ or geometry treatment is unverified."));
			return;
		}
		if (old.unit == null || !Objects.equals(old.unit, now.unit)) {
			changes.add(change(modelIri, oldRevision, newRevision, "INCOMPARABLE_UNIT", old, now, null,
					"Units differ or are unresolved."));
			return;
		}
		if (!Objects.equals(old.material, now.material))
			changes.add(change(modelIri, oldRevision, newRevision, "MATERIAL_CHANGE", old, now, null,
					"Material assignment on the observation changed."));
		if (old.value == null || now.value == null) {
			if (!Objects.equals(old.value, now.value))
				changes.add(change(modelIri, oldRevision, newRevision, "INCOMPARABLE_VALUE", old, now, null,
						"One normalized value is missing or invalid."));
			return;
		}
		BigDecimal delta = now.value.subtract(old.value);
		if (delta.signum() != 0) {
			String code = switch (now.method) {
			case "declared" -> "REVISED_DECLARATION";
			case "geometry-derived" -> "GEOMETRY_CHANGE";
			default -> "ESTIMATE_CHANGED";
			};
			changes.add(change(modelIri, oldRevision, newRevision, code, old, now, delta,
					"Normalized value changed under the same profile and definition."));
		}
	}

	private static Change change(String modelIri, String oldRevision, String newRevision,
			String code, Observation old, Observation now, BigDecimal delta, String reason) {
		String subject = now != null ? now.subject : old.subject;
		String key = modelIri + "|" + oldRevision + "|" + newRevision + "|" + code + "|"
				+ (old == null ? "" : old.iri) + "|" + (now == null ? "" : now.iri);
		String iri = modelIri + "/qto/revision-changes/"
				+ UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
		return new Change(iri, code, subject, old == null ? null : old.iri,
				now == null ? null : now.iri, old == null ? null : old.value,
				now == null ? null : now.value, delta, reason);
	}

	private static Map<String, List<Observation>> group(List<Observation> observations) {
		Map<String, List<Observation>> groups = new HashMap<>();
		for (Observation observation : observations)
			groups.computeIfAbsent(observation.key, ignored -> new ArrayList<>()).add(observation);
		groups.values().forEach(group -> group.sort(Comparator.comparing(Observation::iri)));
		return groups;
	}

	private static List<Observation> read(Model model, String modelIri, String revisionIri) {
		List<Observation> observations = new ArrayList<>();
		model.listResourcesWithProperty(RDF.type, model.createResource(NS + "Observation"))
				.forEachRemaining(resource -> {
					if (!resource.isURIResource()
							|| !resource.hasProperty(model.createProperty(NS + "revision"),
									model.createResource(revisionIri))) return;
					String sourceModel = iri(resource, NS + "model");
					if (!modelIri.equals(sourceModel))
						throw new IllegalArgumentException("QTO observation belongs to another model: " + resource.getURI());
					String subject = iri(resource, NS + "subject");
					String method = literal(resource, NS + "method");
					String name = literal(resource, NS + "name");
					if (subject == null || method == null || name == null)
						throw new IllegalArgumentException("QTO observation lacks subject, method or name: "
								+ resource.getURI());
					String localKey = method + "|" + name + "|"
							+ Objects.toString(literal(resource, NS + "setName"), "");
					String key = subject + "|" + localKey;
					BigDecimal value = null;
					String lexical = literal(resource, NS + "normalizedValue");
					if (lexical != null) {
						try { value = new BigDecimal(lexical); }
						catch (NumberFormatException invalid) { }
					}
					observations.add(new Observation(resource.getURI(), subject, key, localKey,
							literal(resource, NS + "globalId"), method,
							literal(resource, NS + "quantityKind"), literal(resource, NS + "scope"),
							literal(resource, NS + "openingTreatment"),
							literal(resource, NS + "profile"), literal(resource, NS + "profileVersion"),
							iri(resource, UnitResolver.QUDT_SCHEMA + "unit"), iri(resource, NS + "material"),
							value));
				});
		return observations;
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

	private static void requireIri(String value, String name) {
		try {
			URI uri = URI.create(value);
			if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
					&& uri.getHost() != null) return;
		} catch (RuntimeException invalid) { }
		throw new IllegalArgumentException(name + " must be an absolute HTTP(S) IRI");
	}
}
