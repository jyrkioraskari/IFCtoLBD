package org.linkedbuildingdata.ifc2lbd;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

/** Purpose-specific, read-only checks over a legacy topology graph and QTO sidecar. */
public final class QtoReadinessService {
	private static final String NS = QtoDeclaredQuantities.NS;
	private static final String VOLUME_UNIT = UnitResolver.QUDT_UNIT + "M3";

	public enum Profile {
		ELEMENT_COUNT("element-count"), NET_SOLID_VOLUME("net-solid-volume"),
		MATERIAL_VOLUME("material-volume"), ROOM_FACING_FINISH_AREA("room-facing-finish-area");
		private final String id;
		Profile(String id) { this.id = id; }
		public String id() { return id; }
	}

	public record Finding(String iri, String code, String severity, String subjectIri,
			List<String> evidenceIris, String effectOnTotal, String suggestedCorrection) {
		public Finding { evidenceIris = List.copyOf(evidenceIris); }
	}
	public record Report(Profile profile, String revisionIri, String subjectIri,
			boolean ready, List<Finding> findings) {
		public Report { findings = List.copyOf(findings); }

		/** Produces a separate graph. Neither input graph is changed. Caller owns it. */
		public Model toModel() {
			Model output = ModelFactory.createDefaultModel();
			output.setNsPrefix("qto", NS);
			for (Finding finding : findings) {
				Resource resource = output.createResource(finding.iri())
						.addProperty(RDF.type, output.createResource(NS + "Finding"))
						.addProperty(output.createProperty(NS + "revision"), output.createResource(revisionIri))
						.addProperty(output.createProperty(NS + "subject"), output.createResource(subjectIri))
						.addLiteral(output.createProperty(NS + "profile"), profile.id())
						.addLiteral(output.createProperty(NS + "diagnosticCode"), finding.code())
						.addLiteral(output.createProperty(NS + "severity"), finding.severity())
						.addLiteral(output.createProperty(NS + "effectOnTotal"), finding.effectOnTotal())
						.addLiteral(output.createProperty(NS + "suggestedCorrection"), finding.suggestedCorrection());
				for (String evidence : finding.evidenceIris())
					resource.addProperty(output.createProperty(NS + "evidence"), output.createResource(evidence));
			}
			return output;
		}
	}

	private QtoReadinessService() { }

	public static Report check(Model topology, Model quantities, String subjectIri,
			String revisionIri, Profile profile) {
		return check(topology, quantities, subjectIri, revisionIri, profile, null);
	}

	/** A null tolerance leaves two candidates unresolved; otherwise comparison is explicit. */
	public static Report check(Model topology, Model quantities, String subjectIri,
			String revisionIri, Profile profile, QtoReconciler.Tolerance tolerance) {
		Objects.requireNonNull(topology, "topology");
		Objects.requireNonNull(quantities, "quantities");
		Objects.requireNonNull(profile, "profile");
		requireHttpIri(subjectIri, "subjectIri");
		requireHttpIri(revisionIri, "revisionIri");
		Resource subject = topology.createResource(subjectIri);
		List<Finding> findings = new ArrayList<>();
		if (profile == Profile.ROOM_FACING_FINISH_AREA) {
			checkRoom(topology, quantities, subject, revisionIri, profile, findings);
		} else if (!subject.hasProperty(RDF.type, BOT.element)) {
			add(findings, revisionIri, subjectIri, profile, "NOT_AN_ELEMENT", "error",
					List.of(), "blocks total", "Select a mapped BOT element.");
		} else {
			if (profile == Profile.MATERIAL_VOLUME) checkMaterial(subject, revisionIri, profile, findings);
			if (profile != Profile.ELEMENT_COUNT)
				checkVolume(quantities, subjectIri, revisionIri, profile, tolerance, findings);
			if (profile == Profile.MATERIAL_VOLUME)
				add(findings, revisionIri, subjectIri, profile, "HOST_VOLUME_NOT_MATERIAL_VOLUME",
						"error", List.of(), "blocks material total",
						"Provide material-specific part, layer or allocation evidence.");
		}
		findings.sort(Comparator.comparing(Finding::code).thenComparing(Finding::iri));
		boolean ready = findings.stream().noneMatch(finding -> "error".equals(finding.severity()));
		return new Report(profile, revisionIri, subjectIri, ready, findings);
	}

	private static void checkMaterial(Resource element, String revisionIri, Profile profile,
			List<Finding> findings) {
		Set<Resource> materials = new HashSet<>();
		List<String> assignments = new ArrayList<>();
		for (Statement statement : element.listProperties(IFCtoLBDMapping.materialAssignment).toList()) {
			if (!statement.getObject().isResource()) continue;
			Resource assignment = statement.getResource();
			if (assignment.isURIResource()) assignments.add(assignment.getURI());
			assignment.listProperties(IFCtoLBDMapping.assignedMaterial).forEachRemaining(link -> {
				if (link.getObject().isResource()) materials.add(link.getResource());
			});
		}
		if (materials.isEmpty()) add(findings, revisionIri, element.getURI(), profile,
				assignments.isEmpty() ? "MISSING_MATERIAL_ASSIGNMENT" : "MATERIAL_ALLOCATION_REQUIRED",
				"error", assignments, "blocks material total",
				"Provide a direct material or measured constituent allocations.");
		else if (materials.size() != 1) add(findings, revisionIri, element.getURI(), profile,
				"AMBIGUOUS_MATERIAL_ASSIGNMENT", "error", assignments, "blocks material total",
				"Resolve the material assignment for this occurrence.");
	}

	private static void checkVolume(Model quantities, String subjectIri, String revisionIri,
			Profile profile, QtoReconciler.Tolerance tolerance, List<Finding> findings) {
		List<Resource> declared = observations(quantities, subjectIri, revisionIri, "declared", "NetVolume");
		List<Resource> geometry = observations(quantities, subjectIri, revisionIri, "geometry-derived", "NetVolume");
		if (declared.isEmpty() && geometry.isEmpty()) {
			add(findings, revisionIri, subjectIri, profile, "MISSING_NET_VOLUME", "error", List.of(),
					"blocks volume total", "Supply a net-volume declaration or valid solid geometry.");
			return;
		}
		if (declared.size() > 1) add(findings, revisionIri, subjectIri, profile,
				"DUPLICATE_DECLARED_NET_VOLUME", "error", iris(declared), "blocks volume total",
				"Identify the applicable quantity set and source observation.");
		if (geometry.size() > 1) add(findings, revisionIri, subjectIri, profile,
				"DUPLICATE_GEOMETRY_NET_VOLUME", "error", iris(geometry), "blocks volume total",
				"Resolve the geometry source and algorithm version.");
		for (Resource observation : declared) validateVolume(observation, revisionIri, subjectIri,
				profile, findings, false);
		for (Resource observation : geometry) validateVolume(observation, revisionIri, subjectIri,
				profile, findings, true);
		if (declared.size() == 1 && geometry.isEmpty() && !hasError(findings))
			add(findings, revisionIri, subjectIri, profile, "NO_INDEPENDENT_VOLUME_CHECK", "warning",
					iris(declared), "declared value only", "Measure a valid solid and verify opening treatment.");
		if (declared.size() == 1 && geometry.size() == 1) {
			String declaredOpening = literal(declared.getFirst(), "openingTreatment");
			String geometryOpening = literal(geometry.getFirst(), "openingTreatment");
			if (declaredOpening == null || geometryOpening == null
					|| !declaredOpening.equals(geometryOpening)
					|| geometryOpening.contains("unverified"))
				add(findings, revisionIri, subjectIri, profile, "OPENING_TREATMENT_INCOMPARABLE",
						"error", List.of(declared.getFirst().getURI(), geometry.getFirst().getURI()),
						"blocks reconciliation", "Verify that both values use the same opening treatment.");
			else if (!hasError(findings)) {
				List<String> evidence = List.of(declared.getFirst().getURI(), geometry.getFirst().getURI());
				if (tolerance == null) add(findings, revisionIri, subjectIri, profile,
						"RECONCILIATION_REQUIRED", "error", evidence, "blocks volume total",
						"Compare the two candidates with an explicit tolerance and named reference.");
				else {
					var comparison = QtoObservationReconciler.compare(quantities,
							declared.getFirst().getURI(), geometry.getFirst().getURI(), tolerance);
					if ("REVIEW_DIFFERENCE".equals(comparison.code()))
						add(findings, revisionIri, subjectIri, profile, "CONFLICTING_NET_VOLUME", "error",
								evidence, "excludes unresolved conflict from total",
								"Review the IFC declaration and independent solid measurement.");
					else if ("INCOMPARABLE".equals(comparison.code()))
						add(findings, revisionIri, subjectIri, profile, "INCOMPARABLE_NET_VOLUME", "error",
								evidence, "blocks volume total", "Resolve: " + comparison.reason());
					else add(findings, revisionIri, subjectIri, profile, "AGREEMENT_NOT_ACCURACY", "info",
								evidence, "candidates agree within tolerance",
								"Review source scope and use profile precedence before aggregation.");
				}
			}
		}
	}

	private static void validateVolume(Resource observation, String revisionIri, String subjectIri,
			Profile profile, List<Finding> findings, boolean geometry) {
		String code = literal(observation, "diagnosticCode");
		if (code != null) {
			boolean opening = geometry && "OPENING_TREATMENT_UNVERIFIED".equals(code);
			add(findings, revisionIri, subjectIri, profile, code,
					"error", List.of(observation.getURI()),
					opening ? "blocks geometry acceptance and reconciliation" : "blocks volume total",
					opening ? "Verify openings against IFC void relationships and mesh output."
							: "Correct the source quantity or geometry evidence.");
		}
		List<Resource> units = observation.listProperties(observation.getModel().createProperty(
				UnitResolver.QUDT_SCHEMA + "unit")).filterKeep(statement -> statement.getObject().isResource())
				.mapWith(Statement::getResource).toList();
		if (units.size() != 1 || !VOLUME_UNIT.equals(units.getFirst().getURI()))
			add(findings, revisionIri, subjectIri, profile, "INCOMPATIBLE_VOLUME_UNIT", "error",
					List.of(observation.getURI()), "blocks volume total",
					"Resolve the volume unit to cubic metres before calculation.");
		Statement value = observation.getProperty(observation.getModel().createProperty(NS + "normalizedValue"));
		if (value == null || !value.getObject().isLiteral())
			add(findings, revisionIri, subjectIri, profile, "MISSING_NORMALIZED_VOLUME", "error",
					List.of(observation.getURI()), "blocks volume total",
					"Supply a supported numeric volume and unit.");
		else {
			try {
				if (new java.math.BigDecimal(value.getLiteral().getLexicalForm()).signum() < 0)
						add(findings, revisionIri, subjectIri, profile, "NEGATIVE_NET_VOLUME", "error",
								List.of(observation.getURI()), "blocks volume total",
								"Correct the negative source volume.");
			} catch (NumberFormatException invalid) {
				add(findings, revisionIri, subjectIri, profile, "INVALID_NET_VOLUME", "error",
							List.of(observation.getURI()), "blocks volume total",
							"Provide a decimal numeric volume.");
			}
		}
	}

	private static void checkRoom(Model topology, Model quantities, Resource room,
			String revisionIri, Profile profile, List<Finding> findings) {
		if (!room.hasProperty(RDF.type, BOT.space)) {
			add(findings, revisionIri, room.getURI(), profile, "NOT_A_SPACE", "error", List.of(),
					"blocks finish area", "Select a mapped BOT space.");
			return;
		}
		List<Resource> interfaces = topology.listStatements(null, BOT.bot_interfaceOf, room)
				.mapWith(Statement::getSubject).filterKeep(resource -> resource.isURIResource()
						&& resource.hasProperty(RDF.type, BOT.bot_interface)).toList().stream()
				.distinct().sorted(Comparator.comparing(Resource::getURI)).toList();
		if (interfaces.isEmpty()) {
			add(findings, revisionIri, room.getURI(), profile, "MISSING_ROOM_BOUNDARY", "error",
					List.of(), "blocks finish area",
					"Provide verified space boundaries or supported planar contact geometry.");
			return;
		}
		for (Resource face : interfaces) {
			if (observations(quantities, face.getURI(), revisionIri, "geometry-derived", "NetFinishArea").isEmpty()
					&& observations(quantities, face.getURI(), revisionIri, "rule-derived", "NetFinishArea").isEmpty())
				add(findings, revisionIri, room.getURI(), profile, "MISSING_ROOM_PATCH_AREA", "error",
						List.of(face.getURI()), "blocks finish area",
						"Measure and validate the room-facing patch, openings and contacts.");
		}
		if (findings.isEmpty())
			add(findings, revisionIri, room.getURI(), profile, "ROOM_PATCH_VALIDATION_UNAVAILABLE", "error",
					iris(interfaces), "blocks finish area",
					"Verify patch clipping, opening deductions and contacts before acceptance.");
	}

	private static List<Resource> observations(Model model, String subjectIri, String revisionIri,
			String method, String name) {
		return model.listResourcesWithProperty(model.createProperty(NS + "subject"), model.createResource(subjectIri))
				.toList().stream().filter(resource -> resource.isURIResource()
						&& resource.hasProperty(RDF.type, model.createResource(NS + "Observation"))
						&& resource.hasProperty(model.createProperty(NS + "revision"), model.createResource(revisionIri))
						&& resource.hasProperty(model.createProperty(NS + "method"), method)
						&& resource.hasProperty(model.createProperty(NS + "name"), name))
				.sorted(Comparator.comparing(Resource::getURI)).toList();
	}

	private static List<String> iris(List<Resource> resources) {
		return resources.stream().map(Resource::getURI).sorted().toList();
	}

	private static boolean hasError(List<Finding> findings) {
		return findings.stream().anyMatch(finding -> "error".equals(finding.severity()));
	}

	private static String literal(Resource resource, String term) {
		Statement statement = resource.getProperty(resource.getModel().createProperty(NS + term));
		return statement != null && statement.getObject().isLiteral()
				? statement.getLiteral().getString() : null;
	}

	private static void add(List<Finding> findings, String revisionIri, String subjectIri,
			Profile profile, String code, String severity, List<String> evidence,
			String effect, String correction) {
		List<String> sorted = evidence.stream().filter(Objects::nonNull).distinct().sorted().toList();
		String key = revisionIri + "|" + subjectIri + "|" + profile.id() + "|" + code + "|" + sorted;
		String id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
		findings.add(new Finding(revisionIri + "/qto/findings/" + id, code, severity,
				subjectIri, sorted, effect, correction));
	}

	private static void requireHttpIri(String value, String name) {
		try {
			var uri = java.net.URI.create(value);
			if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
					&& uri.getHost() != null) return;
		} catch (RuntimeException invalid) { }
		throw new IllegalArgumentException(name + " must be an absolute HTTP(S) IRI");
	}
}
