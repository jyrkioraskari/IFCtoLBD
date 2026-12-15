package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.core.utils.IfcOWLUtils;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

/** Read-only projection of source IFC quantities into an independent QTO sidecar. */
public final class QtoDeclaredQuantities {
	public static final String NS = "https://w3id.org/ifctolbd/qto/1.0#";
	private static final String PROV = "http://www.w3.org/ns/prov#wasDerivedFrom";
	private static final int MAX_DEPTH = 32;

	private QtoDeclaredQuantities() { }

	public static Model extract(Model source, IfcOWL ifc, Map<Resource, Resource> mappedProducts,
			String modelIri, String revisionIri) {
		if (modelIri == null || !modelIri.matches("https?://.+"))
			throw new IllegalArgumentException("modelIri must be an absolute HTTP(S) IRI");
		if (revisionIri == null || !revisionIri.matches("https?://.+"))
			throw new IllegalArgumentException("revisionIri must be an absolute HTTP(S) IRI");
		Model output = ModelFactory.createDefaultModel();
		output.setNsPrefix("qto", NS);
		output.setNsPrefix("qudt", UnitResolver.QUDT_SCHEMA);
		output.setNsPrefix("prov", "http://www.w3.org/ns/prov#");
		UnitResolver units = UnitResolver.fromProject(source, ifc);
		List<Resource> sets = IfcOWLUtils.listQuantitySets(ifc, source).stream()
				.filter(RDFNode::isResource).map(RDFNode::asResource)
				.sorted(Comparator.comparing(Resource::toString)).toList();
		for (Resource set : sets) {
			List<Resource> owners = owners(source, set);
			String setName = text(set, "name_IfcRoot");
			for (Resource owner : owners) {
				Resource mapped = mappedProducts.get(owner);
				if (mapped == null || !mapped.isURIResource()) continue;
				for (Resource quantity : objects(set, "quantities_IfcElementQuantity"))
					visit(output, units, ifc, quantity, set, setName, owner, mapped,
							modelIri, revisionIri, null, "", new HashSet<>(), 0);
			}
		}
		return output;
	}

	private static void visit(Model out, UnitResolver units, IfcOWL ifc, Resource quantity,
			Resource set, String setName, Resource owner, Resource mapped, String modelIri,
			String revisionIri, Resource parent, String parentPath, Set<Resource> path, int depth) {
		String name = text(quantity, "name_IfcPhysicalQuantity");
		String sourcePath = parentPath + "/" + quantity.getURI();
		Resource observation = out.createResource(modelIri + "/qto/" + stableId(revisionIri + "|"
				+ owner + "|" + set + "|" + sourcePath));
		observation.addProperty(RDF.type, term(out, "Observation"))
				.addProperty(term(out, "model"), out.createResource(modelIri))
				.addProperty(term(out, "revision"), out.createResource(revisionIri))
				.addProperty(term(out, "subject"), out.createResource(mapped.getURI()))
				.addProperty(term(out, "sourceSet"), out.createResource(set.getURI()))
				.addProperty(term(out, "sourceQuantity"), out.createResource(quantity.getURI()))
				.addProperty(out.createProperty(PROV), out.createResource(quantity.getURI()))
				.addLiteral(term(out, "sourcePath"), sourcePath)
				.addLiteral(term(out, "origin"), "occurrence")
				.addLiteral(term(out, "method"), "declared");
		if (parent != null) observation.addProperty(term(out, "parentQuantity"), parent);
		if (name != null) observation.addLiteral(term(out, "name"), name);
		if (setName != null) observation.addLiteral(term(out, "setName"), setName);
		String globalId = IfcOWLUtils.getGUID(owner, ifc);
		if (globalId != null) observation.addLiteral(term(out, "globalId"), globalId);
		Statement ownerType = owner.getProperty(RDF.type);
		if (ownerType != null && ownerType.getObject().isResource())
			observation.addLiteral(term(out, "subjectIfcClass"), ownerType.getResource().getLocalName());
		String description = text(quantity, "description_IfcPhysicalQuantity");
		if (description != null) observation.addLiteral(term(out, "description"), description);
		String measurementMethod = text(set, "methodOfMeasurement_IfcElementQuantity");
		if (measurementMethod != null) observation.addLiteral(term(out, "methodOfMeasurement"), measurementMethod);
		String formula = textStarting(quantity, "formula_");
		if (formula != null) observation.addLiteral(term(out, "formula"), formula);
		String ifcClass = quantity.getProperty(RDF.type) == null ? null
				: quantity.getProperty(RDF.type).getResource().getLocalName();
		if (ifcClass != null) observation.addLiteral(term(out, "ifcClass"), ifcClass);
		if (ifcClass != null && ifcClass.startsWith("IfcQuantity"))
			observation.addLiteral(term(out, "quantityKind"), ifcClass.substring("IfcQuantity".length()));

		if (depth > MAX_DEPTH) { diagnostic(out, observation, "DEPTH_LIMIT"); return; }
		if (!path.add(quantity)) { diagnostic(out, observation, "QUANTITY_CYCLE"); return; }
		List<Resource> children = objects(quantity, "hasQuantities_IfcPhysicalComplexQuantity");
		if (!children.isEmpty()) {
			for (Resource child : children) visit(out, units, ifc, child, set, setName, owner,
					mapped, modelIri, revisionIri, observation, sourcePath, path, depth + 1);
		} else {
			writeValue(out, units, ifc, quantity, observation);
		}
		path.remove(quantity);
	}

	private static void writeValue(Model out, UnitResolver units, IfcOWL ifc,
			Resource quantity, Resource observation) {
		List<Statement> values = quantity.listProperties().filterKeep(statement ->
				statement.getPredicate().getLocalName().contains("Value_")).toList();
		for (Statement statement : values) {
			if (!statement.getObject().isResource()) continue;
			Resource valueNode = statement.getResource();
			RDFNode raw = scalar(valueNode);
			if (raw == null || !raw.isLiteral()) continue;
			BigDecimal value;
			try { value = new BigDecimal(raw.asLiteral().getLexicalForm()); }
			catch (NumberFormatException exception) { diagnostic(out, observation, "NON_NUMERIC_VALUE"); continue; }
			observation.addLiteral(term(out, "rawValue"), value);
			Resource valueType = valueNode.getProperty(RDF.type) == null ? null
					: valueNode.getProperty(RDF.type).getResource();
			Resource explicitUnit = objects(quantity, "unit_IfcPhysicalSimpleQuantity").stream()
					.findFirst().orElse(null);
			UnitResolver.Resolution unit = units.resolve(explicitUnit, valueType, ifc);
			observation.addLiteral(term(out, "unitSource"), explicitUnit == null ? "project" : "explicit");
			if (explicitUnit != null) observation.addProperty(term(out, "sourceUnit"),
					out.createResource(explicitUnit.getURI()));
			if (unit.isResolved()) {
				observation.addProperty(out.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
					out.createResource(unit.qudtUri()));
				BigDecimal multiplier = siMultiplier(unit.qudtUri());
				if (!compatible(quantity, unit.qudtUri())) diagnostic(out, observation, "INCOMPATIBLE_UNIT");
				else if (multiplier != null) observation.addLiteral(term(out, "normalizedValue"),
						value.multiply(unit.multiplier()).multiply(multiplier));
				else diagnostic(out, observation, "UNSUPPORTED_UNIT_CONVERSION");
			} else diagnostic(out, observation, "UNRESOLVED_UNIT");
		}
		if (values.isEmpty()) diagnostic(out, observation, "MISSING_VALUE");
	}

	private static boolean compatible(Resource quantity, String unit) {
		Statement type = quantity.getProperty(RDF.type);
		if (type == null || !type.getObject().isResource()) return false;
		String kind = type.getResource().getLocalName();
		String local = unit.substring(unit.lastIndexOf('/') + 1);
		return switch (kind) {
		case "IfcQuantityLength" -> local.equals("M") || local.equals("MilliM");
		case "IfcQuantityArea" -> local.equals("M2") || local.equals("MilliM2");
		case "IfcQuantityVolume" -> local.equals("M3") || local.equals("MilliM3");
		case "IfcQuantityWeight" -> local.equals("KiloGM") || local.equals("GM");
		case "IfcQuantityTime" -> local.equals("SEC");
		case "IfcQuantityCount" -> local.equals("UNITLESS");
		default -> false;
		};
	}

	private static BigDecimal siMultiplier(String unit) {
		String local = unit.substring(unit.lastIndexOf('/') + 1);
		return switch (local) {
		case "M", "M2", "M3", "KiloGM", "SEC", "UNITLESS" -> BigDecimal.ONE;
		case "MilliM" -> new BigDecimal("0.001");
		case "MilliM2" -> new BigDecimal("0.000001");
		case "MilliM3" -> new BigDecimal("0.000000001");
		case "GM" -> new BigDecimal("0.001");
		default -> null;
		};
	}

	private static RDFNode scalar(Resource resource) {
		for (Statement statement : resource.listProperties().toList())
			if (statement.getPredicate().getLocalName().startsWith("has")
					&& statement.getObject().isLiteral()) return statement.getObject();
		return null;
	}

	private static List<Resource> owners(Model model, Resource set) {
		List<Resource> result = new ArrayList<>();
		model.listStatements(null, null, set).forEachRemaining(statement -> {
			if (!"relatingPropertyDefinition_IfcRelDefinesByProperties".equals(
					statement.getPredicate().getLocalName())) return;
			result.addAll(objects(statement.getSubject(), "relatedObjects_IfcRelDefinesByProperties"));
		});
		return result.stream().distinct().sorted(Comparator.comparing(Resource::toString)).toList();
	}

	private static List<Resource> objects(Resource subject, String predicate) {
		return subject.listProperties().filterKeep(statement ->
				predicate.equals(statement.getPredicate().getLocalName()) && statement.getObject().isResource())
				.mapWith(Statement::getResource).toList().stream()
				.sorted(Comparator.comparing(Resource::toString)).toList();
	}

	private static String text(Resource resource, String predicate) {
		for (Statement statement : resource.listProperties().toList()) {
			if (!predicate.equalsIgnoreCase(statement.getPredicate().getLocalName())
					|| !statement.getObject().isResource()) continue;
			RDFNode scalar = scalar(statement.getResource());
			if (scalar != null && scalar.isLiteral()) return scalar.asLiteral().getString();
		}
		return null;
	}
	private static String textStarting(Resource resource, String prefix) {
		for (Statement statement : resource.listProperties().toList()) {
			if (!statement.getPredicate().getLocalName().startsWith(prefix)
					|| !statement.getObject().isResource()) continue;
			RDFNode scalar = scalar(statement.getResource());
			if (scalar != null && scalar.isLiteral()) return scalar.asLiteral().getString();
		}
		return null;
	}

	private static Property term(Model model, String local) { return model.createProperty(NS + local); }
	private static void diagnostic(Model model, Resource observation, String code) {
		observation.addLiteral(term(model, "diagnosticCode"), code);
	}
	private static String stableId(String key) {
		return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
	}
}
