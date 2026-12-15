package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.operation.union.UnaryUnionOp;

/** Measures supplied planar room-facing patches; boundary geometry detection is a separate step. */
public final class QtoRoomFacingSurface {
	private static final String NS = QtoDeclaredQuantities.NS;
	private static final String PROV = "http://www.w3.org/ns/prov#wasDerivedFrom";
	public static final String ALGORITHM_VERSION = "planar-patch-overlay-1.0";

	public enum Side { SIDE_A, SIDE_B, UNSPECIFIED }
	public record Region(Polygon polygon, String evidenceIri) {
		public Region {
			requirePolygon(polygon, "region");
			requireIri(evidenceIri, "evidenceIri");
			polygon = (Polygon) polygon.copy();
		}
		@Override public Polygon polygon() { return (Polygon) polygon.copy(); }
	}
	public record Reveal(BigDecimal squareMetres, String evidenceIri) {
		public Reveal {
			Objects.requireNonNull(squareMetres, "squareMetres");
			if (squareMetres.signum() < 0) throw new IllegalArgumentException("Reveal area must be nonnegative");
			requireIri(evidenceIri, "evidenceIri");
		}
	}
	public record Input(String modelIri, String revisionIri, String roomIri, String wallIri,
			String boundaryIri, Side side, String patchKey, Polygon patch, String coordinateUnitIri,
			List<Region> openings, List<Region> contacts, List<Reveal> reveals) {
		public Input {
			requireIri(modelIri, "modelIri");
			requireIri(revisionIri, "revisionIri");
			requireIri(roomIri, "roomIri");
			requireIri(wallIri, "wallIri");
			requireIri(boundaryIri, "boundaryIri");
			Objects.requireNonNull(side, "side");
			if (patchKey == null || patchKey.isBlank())
				throw new IllegalArgumentException("patchKey must identify this source patch");
			requirePolygon(patch, "patch");
			patch = (Polygon) patch.copy();
			if (!(UnitResolver.QUDT_UNIT + "M").equals(coordinateUnitIri))
				throw new IllegalArgumentException("Planar coordinates must be in metres");
			openings = List.copyOf(openings);
			contacts = List.copyOf(contacts);
			reveals = List.copyOf(reveals);
		}
		@Override public Polygon patch() { return (Polygon) patch.copy(); }
	}
	public record Result(Input input, QtoMeasurementProfile profile, String patchIri, String observationIri,
			BigDecimal grossSquareMetres, BigDecimal openingDeductionSquareMetres,
			BigDecimal contactExclusionSquareMetres, BigDecimal revealContributionSquareMetres,
			BigDecimal netSquareMetres, List<String> deductedOpeningIris, List<String> excludedOpeningIris) {
		public Result {
			deductedOpeningIris = List.copyOf(deductedOpeningIris);
			excludedOpeningIris = List.copyOf(excludedOpeningIris);
		}
		/** Produces provisional evidence in a detached graph; caller owns the model. */
		public Model toModel() {
			Model output = ModelFactory.createDefaultModel();
			output.setNsPrefix("qto", NS);
			output.setNsPrefix("bot", BOT.ns);
			Resource patch = output.createResource(patchIri)
					.addProperty(RDF.type, output.createResource(NS + "SurfacePatch"))
					.addProperty(RDF.type, BOT.bot_interface)
					.addProperty(BOT.bot_interfaceOf, output.createResource(input.roomIri()))
					.addProperty(BOT.bot_interfaceOf, output.createResource(input.wallIri()))
					.addProperty(output.createProperty(NS + "room"), output.createResource(input.roomIri()))
					.addProperty(output.createProperty(NS + "wall"), output.createResource(input.wallIri()))
					.addProperty(output.createProperty(NS + "sourceBoundary"), output.createResource(input.boundaryIri()))
					.addProperty(output.createProperty(PROV), output.createResource(input.boundaryIri()))
					.addLiteral(output.createProperty(NS + "side"), input.side().name())
					.addLiteral(output.createProperty(NS + "sourcePath"), input.patchKey())
					.addLiteral(output.createProperty(NS + "geometryWkt"), input.patch().toText());
			for (Region region : input.openings()) patch.addProperty(output.createProperty(NS + "openingEvidence"),
					output.createResource(region.evidenceIri()));
			for (String iri : deductedOpeningIris) patch.addProperty(
					output.createProperty(NS + "deductedOpeningEvidence"), output.createResource(iri));
			for (String iri : excludedOpeningIris) patch.addProperty(
					output.createProperty(NS + "excludedOpeningEvidence"), output.createResource(iri));
			for (Region region : input.contacts()) patch.addProperty(output.createProperty(NS + "contactEvidence"),
					output.createResource(region.evidenceIri()));
			for (Reveal reveal : input.reveals()) patch.addProperty(output.createProperty(NS + "revealEvidence"),
					output.createResource(reveal.evidenceIri()));
			output.createResource(observationIri)
					.addProperty(RDF.type, output.createResource(NS + "Observation"))
					.addProperty(output.createProperty(NS + "model"), output.createResource(input.modelIri()))
					.addProperty(output.createProperty(NS + "revision"), output.createResource(input.revisionIri()))
					.addProperty(output.createProperty(NS + "subject"), patch)
					.addProperty(output.createProperty(PROV), output.createResource(input.boundaryIri()))
					.addLiteral(output.createProperty(NS + "method"), "rule-derived")
					.addLiteral(output.createProperty(NS + "name"), "NetFinishArea")
					.addLiteral(output.createProperty(NS + "quantityKind"), "Area")
					.addLiteral(output.createProperty(NS + "scope"), "room-facing-patch")
					.addLiteral(output.createProperty(NS + "profile"), profile.id())
					.addLiteral(output.createProperty(NS + "profileVersion"), profile.version())
					.addLiteral(output.createProperty(NS + "illustrative"), profile.illustrative())
					.addLiteral(output.createProperty(NS + "openingThreshold"),
							profile.openingThresholdSquareMetres())
					.addLiteral(output.createProperty(NS + "openingComparator"),
							profile.openingComparator().name())
					.addLiteral(output.createProperty(NS + "revealTreatment"),
							profile.revealTreatment().name())
					.addLiteral(output.createProperty(NS + "algorithmVersion"), ALGORITHM_VERSION)
					.addLiteral(output.createProperty(NS + "assumption"),
							"Planar metre-coordinate patch supplied; spatial fit and opening mapping unverified.")
					.addLiteral(output.createProperty(NS + "diagnosticCode"), "SUPPLIED_PATCH_GEOMETRY_UNVERIFIED")
					.addLiteral(output.createProperty(NS + "grossArea"), grossSquareMetres)
					.addLiteral(output.createProperty(NS + "openingDeduction"), openingDeductionSquareMetres)
					.addLiteral(output.createProperty(NS + "contactExclusion"), contactExclusionSquareMetres)
					.addLiteral(output.createProperty(NS + "revealContribution"), revealContributionSquareMetres)
					.addLiteral(output.createProperty(NS + "normalizedValue"), netSquareMetres)
					.addProperty(output.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
							output.createResource(UnitResolver.QUDT_UNIT + "M2"));
			return output;
		}
	}
	public record Aggregate(String roomIri, String revisionIri, String profileId,
			String profileVersion, BigDecimal squareMetres,
			List<String> patchIris) {
		public Aggregate { patchIris = List.copyOf(patchIris); }
	}

	private QtoRoomFacingSurface() { }

	/** Source interface must link exactly the chosen room and wall. */
	public static Result measure(Model topology, Input input) {
		return measure(topology, input, QtoMeasurementProfile.builtIn("physical-v1"));
	}

	/** Source interface must link exactly the chosen room and wall. */
	public static Result measure(Model topology, Input input, QtoMeasurementProfile profile) {
		Objects.requireNonNull(topology, "topology");
		Objects.requireNonNull(input, "input");
		Objects.requireNonNull(profile, "profile");
		Resource room = topology.createResource(input.roomIri());
		Resource wall = topology.createResource(input.wallIri());
		if (!room.hasProperty(RDF.type, BOT.space))
			throw new IllegalArgumentException("Selected room is not a mapped BOT space");
		if (!wall.hasProperty(RDF.type, BOT.element) || !applicableWallClass(wall, profile))
			throw new IllegalArgumentException("Selected wall is outside the profile applicability");
		Resource boundary = topology.createResource(input.boundaryIri());
		if (!boundary.hasProperty(RDF.type, BOT.bot_interface)
				|| !boundary.hasProperty(BOT.bot_interfaceOf, topology.createResource(input.roomIri()))
				|| !boundary.hasProperty(BOT.bot_interfaceOf, topology.createResource(input.wallIri())))
			throw new IllegalArgumentException("Boundary does not link the chosen room and wall");
		try {
			OpeningSelection openingSelection = selectOpenings(input.patch(), input.openings(), profile);
			Geometry opening = openingSelection.union();
			Geometry contact = clippedUnion(input.patch(), input.contacts()).difference(opening);
			BigDecimal gross = area(input.patch());
			BigDecimal openings = area(opening);
			BigDecimal contacts = area(contact);
			BigDecimal reveals = profile.revealTreatment() == QtoMeasurementProfile.RevealTreatment.EXCLUDE
					? BigDecimal.ZERO : input.reveals().stream().map(Reveal::squareMetres)
						.reduce(BigDecimal.ZERO, BigDecimal::add);
			BigDecimal net = gross.subtract(openings).subtract(contacts).add(reveals);
			if (net.signum() < 0) throw new IllegalArgumentException("Exclusions exceed the patch area");
			String key = input.revisionIri() + "|" + input.roomIri() + "|" + input.wallIri()
					+ "|" + input.boundaryIri() + "|" + input.side() + "|" + input.patchKey();
			String patchIri = input.modelIri() + "/qto/patches/" + stableId(key);
			String observationIri = input.modelIri() + "/qto/patch-area/" + stableId(key + "|"
					+ profile.id() + "|" + profile.version() + "|" + ALGORITHM_VERSION);
			return new Result(input, profile, patchIri, observationIri, gross, openings, contacts, reveals,
					net, openingSelection.deductedIris(), openingSelection.excludedIris());
		} catch (org.locationtech.jts.geom.TopologyException invalid) {
			throw new IllegalArgumentException("Patch clipping failed for supplied planar geometry", invalid);
		}
	}

	private static boolean applicableWallClass(Resource wall, QtoMeasurementProfile profile) {
		return wall.listProperties(RDF.type).mapWith(statement -> statement.getObject())
				.filterKeep(node -> node.isResource()).mapWith(node -> node.asResource().getLocalName())
				.filterKeep(local -> profile.applicableIfcClasses().contains(local)
						|| profile.applicableIfcClasses().contains("Ifc" + local)).hasNext();
	}

	/** Counts each patch once within a room; opposite room faces remain distinct. */
	public static Aggregate aggregateByRoom(List<Result> results, String roomIri, String revisionIri) {
		Objects.requireNonNull(results, "results");
		requireIri(roomIri, "roomIri");
		requireIri(revisionIri, "revisionIri");
		var selected = new LinkedHashMap<String, Result>();
		String profileId = null;
		String profileVersion = null;
		for (Result result : results) {
			if (!roomIri.equals(result.input().roomIri()) || !revisionIri.equals(result.input().revisionIri())) continue;
			if (profileId == null) {
				profileId = result.profile().id();
				profileVersion = result.profile().version();
			} else if (!profileId.equals(result.profile().id()) || !profileVersion.equals(result.profile().version()))
				throw new IllegalArgumentException("Cannot aggregate patches under different rule profiles");
			Result previous = selected.putIfAbsent(result.patchIri(), result);
			if (previous != null && !samePatch(previous, result))
				throw new IllegalArgumentException("Conflicting patch results for " + result.patchIri());
		}
		List<String> sorted = selected.keySet().stream().sorted().toList();
		BigDecimal total = sorted.isEmpty() ? null : sorted.stream()
				.map(iri -> selected.get(iri).netSquareMetres())
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		return new Aggregate(roomIri, revisionIri, profileId, profileVersion, total, sorted);
	}

	private static boolean samePatch(Result first, Result second) {
		return first.profile().id().equals(second.profile().id())
				&& first.profile().version().equals(second.profile().version())
				&& first.grossSquareMetres().compareTo(second.grossSquareMetres()) == 0
				&& first.openingDeductionSquareMetres().compareTo(second.openingDeductionSquareMetres()) == 0
				&& first.contactExclusionSquareMetres().compareTo(second.contactExclusionSquareMetres()) == 0
				&& first.revealContributionSquareMetres().compareTo(second.revealContributionSquareMetres()) == 0
				&& first.netSquareMetres().compareTo(second.netSquareMetres()) == 0
				&& first.deductedOpeningIris().equals(second.deductedOpeningIris())
				&& first.excludedOpeningIris().equals(second.excludedOpeningIris())
				&& first.input().patch().equalsExact(second.input().patch())
				&& regionSignature(first.input().openings()).equals(regionSignature(second.input().openings()))
				&& regionSignature(first.input().contacts()).equals(regionSignature(second.input().contacts()))
				&& first.input().reveals().equals(second.input().reveals());
	}

	private static List<String> regionSignature(List<Region> regions) {
		return regions.stream().map(region -> region.evidenceIri() + "|" + region.polygon().toText())
				.distinct().sorted().toList();
	}

	private record OpeningSelection(Geometry union, List<String> deductedIris, List<String> excludedIris) { }

	private static OpeningSelection selectOpenings(Polygon patch, List<Region> regions,
			QtoMeasurementProfile profile) {
		List<Geometry> clipped = new ArrayList<>();
		List<String> deducted = new ArrayList<>();
		List<String> excluded = new ArrayList<>();
		for (Region region : regions) {
			Geometry regionOnPatch = patch.intersection(region.polygon());
			if (profile.deductOpening(area(regionOnPatch))) {
				clipped.add(regionOnPatch);
				deducted.add(region.evidenceIri());
			} else excluded.add(region.evidenceIri());
		}
		Geometry union = clipped.isEmpty() ? patch.getFactory().createGeometryCollection(new Geometry[0])
				: UnaryUnionOp.union(clipped);
		return new OpeningSelection(union, deducted.stream().distinct().sorted().toList(),
				excluded.stream().distinct().sorted().toList());
	}

	private static Geometry clippedUnion(Polygon patch, List<Region> regions) {
		if (regions.isEmpty()) return patch.getFactory().createGeometryCollection(new Geometry[0]);
		List<Geometry> clipped = new ArrayList<>();
		for (Region region : regions) clipped.add(patch.intersection(region.polygon()));
		return UnaryUnionOp.union(clipped);
	}

	private static BigDecimal area(Geometry geometry) {
		double value = geometry.getArea();
		if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid planar area");
		return BigDecimal.valueOf(value);
	}

	private static void requirePolygon(Polygon polygon, String name) {
		Objects.requireNonNull(polygon, name);
		if (polygon.isEmpty() || !polygon.isValid())
			throw new IllegalArgumentException(name + " must be a nonempty valid polygon");
		for (Coordinate coordinate : polygon.getCoordinates())
			if (!Double.isFinite(coordinate.x) || !Double.isFinite(coordinate.y))
				throw new IllegalArgumentException(name + " coordinates must be finite");
	}

	private static String stableId(String key) {
		return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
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
