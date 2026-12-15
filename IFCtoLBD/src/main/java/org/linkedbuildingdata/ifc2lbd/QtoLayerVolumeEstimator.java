package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.namespace.BMO;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

/** Estimates one material layer occurrence from an explicit area and nominal thickness. */
public final class QtoLayerVolumeEstimator {
	private static final String NS = QtoDeclaredQuantities.NS;
	private static final String PROV = "http://www.w3.org/ns/prov#wasDerivedFrom";
	public static final String ALGORITHM_VERSION = "layer-area-times-thickness-1.0";

	public enum ExtentKind { LAYER_SPECIFIC, HOST_AREA }
	public record AreaEvidence(BigDecimal squareMetres, String evidenceIri, ExtentKind kind) {
		public AreaEvidence {
			Objects.requireNonNull(squareMetres, "squareMetres");
			Objects.requireNonNull(kind, "kind");
			if (squareMetres.signum() < 0) throw new IllegalArgumentException("Area must be nonnegative");
			requireIri(evidenceIri, "evidenceIri");
		}
	}
	public record Result(String modelIri, String revisionIri, String elementIri,
			String layerOccurrenceIri, String membershipIri, String layerIri, String materialIri,
			String thicknessEvidenceIri, int order, AreaEvidence area,
			BigDecimal thicknessMetres, BigDecimal cubicMetres, String observationIri,
			String assumption) {
		/** Produces a detached estimate graph. Caller owns the returned model. */
		public Model toModel() {
			Model output = ModelFactory.createDefaultModel();
			output.setNsPrefix("qto", NS);
			output.setNsPrefix("qudt", UnitResolver.QUDT_SCHEMA);
			output.createResource(layerOccurrenceIri)
					.addProperty(RDF.type, output.createResource(NS + "LayerOccurrence"))
					.addProperty(output.createProperty(NS + "parent"), output.createResource(elementIri))
					.addProperty(output.createProperty(NS + "layer"), output.createResource(layerIri))
					.addProperty(output.createProperty(NS + "layerMembership"), output.createResource(membershipIri))
					.addProperty(output.createProperty(NS + "material"), output.createResource(materialIri))
					.addProperty(output.createProperty(PROV), output.createResource(thicknessEvidenceIri))
					.addLiteral(output.createProperty(NS + "layerOrder"), order)
					.addLiteral(output.createProperty(NS + "inputThicknessMetres"), thicknessMetres);
			Resource observation = output.createResource(observationIri)
					.addProperty(RDF.type, output.createResource(NS + "Observation"))
					.addProperty(output.createProperty(NS + "model"), output.createResource(modelIri))
					.addProperty(output.createProperty(NS + "revision"), output.createResource(revisionIri))
					.addProperty(output.createProperty(NS + "subject"), output.createResource(layerOccurrenceIri))
					.addProperty(output.createProperty(NS + "parent"), output.createResource(elementIri))
					.addProperty(output.createProperty(NS + "layer"), output.createResource(layerIri))
					.addProperty(output.createProperty(NS + "layerMembership"), output.createResource(membershipIri))
					.addProperty(output.createProperty(NS + "material"), output.createResource(materialIri))
					.addProperty(output.createProperty(NS + "areaEvidence"), output.createResource(area.evidenceIri()))
					.addProperty(output.createProperty(PROV), output.createResource(area.evidenceIri()))
					.addProperty(output.createProperty(PROV), output.createResource(thicknessEvidenceIri))
					.addLiteral(output.createProperty(NS + "method"), "estimated")
					.addLiteral(output.createProperty(NS + "name"), "LayerVolume")
					.addLiteral(output.createProperty(NS + "quantityKind"), "Volume")
					.addLiteral(output.createProperty(NS + "scope"),
							area.kind() == ExtentKind.LAYER_SPECIFIC ? "layer-specific-extent" : "host-area-alternative")
					.addLiteral(output.createProperty(NS + "algorithmVersion"), ALGORITHM_VERSION)
					.addLiteral(output.createProperty(NS + "assumption"), assumption)
					.addLiteral(output.createProperty(NS + "layerOrder"), order)
					.addLiteral(output.createProperty(NS + "inputAreaSquareMetres"), area.squareMetres())
					.addLiteral(output.createProperty(NS + "inputThicknessMetres"), thicknessMetres)
					.addLiteral(output.createProperty(NS + "normalizedValue"), cubicMetres)
					.addProperty(output.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
							output.createResource(UnitResolver.QUDT_UNIT + "M3"));
			return output;
		}
	}

	private QtoLayerVolumeEstimator() { }

	/** The area is supplied by the caller; this method does not infer a layer extent. */
	public static Result estimate(Model structure, Model properties, String modelIri, String revisionIri,
			String elementIri, String membershipIri, AreaEvidence area) {
		Objects.requireNonNull(structure, "structure");
		Objects.requireNonNull(properties, "properties");
		Objects.requireNonNull(area, "area");
		requireIri(modelIri, "modelIri");
		requireIri(revisionIri, "revisionIri");
		requireIri(elementIri, "elementIri");
		requireIri(membershipIri, "membershipIri");
		Resource element = structure.createResource(elementIri);
		Resource membership = structure.createResource(membershipIri);
		List<Resource> matching = new ArrayList<>();
		for (Statement assignmentLink : element.listProperties(IFCtoLBDMapping.materialAssignment).toList()) {
			if (!assignmentLink.getObject().isResource()) continue;
			Resource definition = assignmentLink.getResource()
					.getPropertyResourceValue(IFCtoLBDMapping.assignedMaterialDefinition);
			if (definition != null && definition.hasProperty(IFCtoLBDMapping.layerMembership, membership))
				matching.add(definition);
		}
		if (matching.size() != 1)
			throw new IllegalArgumentException("Layer membership is absent or ambiguous for this element");
		Resource layer = oneResource(membership, IFCtoLBDMapping.layer, "layer");
		Resource material = oneResource(layer, BMO.hasMaterial, "layer material");
		Statement orderStatement = membership.getProperty(IFCtoLBDMapping.position);
		if (orderStatement == null || !orderStatement.getObject().isLiteral())
			throw new IllegalArgumentException("Layer order is missing");
		int order;
		try { order = orderStatement.getInt(); }
		catch (RuntimeException invalid) { throw new IllegalArgumentException("Layer order is invalid", invalid); }
		if (order < 1) throw new IllegalArgumentException("Layer order must be positive");
		Resource values = properties.createResource(layer.getURI());
		Resource thicknessEvidence = oneResource(values, IFCtoLBDMapping.thicknessQuantity,
				"normalized thickness evidence");
		Resource thicknessUnit = oneResource(thicknessEvidence,
				properties.createProperty(UnitResolver.QUDT_SCHEMA + "unit"), "thickness unit");
		if (!(UnitResolver.QUDT_UNIT + "M").equals(thicknessUnit.getURI()))
			throw new IllegalArgumentException("Layer thickness must resolve to metres");
		BigDecimal thickness = decimal(values, BMO.hasThickness, "normalized layer thickness");
		BigDecimal evidenceValue = decimal(thicknessEvidence,
				properties.createProperty(UnitResolver.QUDT_SCHEMA + "numericValue"), "thickness evidence value");
		if (thickness.compareTo(evidenceValue) != 0)
			throw new IllegalArgumentException("Layer thickness conflicts with its normalized evidence");
		if (thickness.signum() < 0) throw new IllegalArgumentException("Layer thickness must be nonnegative");
		BigDecimal cubicMetres = area.squareMetres().multiply(thickness);
		String occurrenceIri = modelIri + "/qto/layer-occurrences/" + stableId(revisionIri + "|" + elementIri
				+ "|" + membershipIri);
		String observationIri = modelIri + "/qto/layer-volume/" + stableId(revisionIri + "|" + elementIri
				+ "|" + membershipIri + "|" + area.evidenceIri() + "|" + area.kind() + "|" + ALGORITHM_VERSION);
		String assumption = area.kind() == ExtentKind.LAYER_SPECIFIC
				? "Supplied layer-specific area; extent has not been independently verified by this service."
				: "Host area applied to this layer; layer-specific coverage has not been established.";
		return new Result(modelIri, revisionIri, elementIri, occurrenceIri, membershipIri,
				layer.getURI(), material.getURI(), thicknessEvidence.getURI(), order, area,
				thickness, cubicMetres, observationIri, assumption);
	}

	private static Resource oneResource(Resource subject, org.apache.jena.rdf.model.Property predicate, String name) {
		var statements = subject.listProperties(predicate).toList();
		if (statements.size() != 1 || !statements.getFirst().getObject().isURIResource())
			throw new IllegalArgumentException(name + " is missing or ambiguous");
		return statements.getFirst().getResource();
	}

	private static BigDecimal decimal(Resource subject, org.apache.jena.rdf.model.Property predicate, String name) {
		var statements = subject.listProperties(predicate).toList();
		if (statements.size() != 1 || !statements.getFirst().getObject().isLiteral())
			throw new IllegalArgumentException(name + " is missing or ambiguous");
		try { return new BigDecimal(statements.getFirst().getLiteral().getLexicalForm()); }
		catch (NumberFormatException invalid) { throw new IllegalArgumentException(name + " is invalid", invalid); }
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
