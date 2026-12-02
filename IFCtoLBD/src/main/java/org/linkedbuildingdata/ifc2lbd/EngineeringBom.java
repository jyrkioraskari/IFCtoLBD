package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Detached, deterministic E-BOM; incomplete occurrences remain visible. */
public record EngineeringBom(String schemaVersion, String profileId, String profileVersion,
		String sourceModel, String sourceRevision, List<Line> occurrences, List<Rollup> rollups,
		Map<String, Long> readiness) {
	public record Evidence(String rawValue, String sourcePath, String sourceObject, String originalUnit,
			String normalizedValue, String normalizedUnit) { }
	public record Line(String id, String lbdIri, String globalId, String ifcClass, String type,
			String designCode, Evidence designCodeEvidence, Map<String, Evidence> technical,
			Evidence quantity, String system, String assembly, String storey, String apartment,
			List<String> locations,
			String allocation, Map<String, String> allocationSplits, String workPackage,
			List<String> diagnostics) { }
	public record Contribution(String occurrenceId, String amount) { }
	public record Rollup(String id, String group, String designCode, String variant, String unit,
			String quantity, List<Contribution> contributions) { }
	private record RollupKey(String group, String designCode, String variant, String unit) { }

	static EngineeringBom extract(ConversionRequest request, BomProfile profile, Model ifc, IfcOWL ontology,
			Map<Resource, Resource> mapped, Model lbd) {
		String revision;
		try { revision = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
				.digest(Files.readAllBytes(Path.of(request.getIfcFilename())))); }
		catch (Exception error) { throw new IllegalStateException("Could not hash source IFC", error); }
		Map<String, BomProfile.Item> rules = new LinkedHashMap<>();
		profile.items().forEach(item -> rules.put(item.ifcClass(), item));
		List<Line> lines = new ArrayList<>();
		for (var entry : mapped.entrySet()) {
			Resource source = entry.getKey();
			String ifcClass = ifcClass(source, ontology);
			BomProfile.Item rule = rules.get(ifcClass);
			if (rule == null || !entry.getValue().isURIResource()) continue;
			String globalId = IfcMappingSupport.scalar(source, ontology, "globalId_IfcRoot");
			if (globalId == null) continue;
			Resource type = relatedType(ifc, source, ontology);
			List<String> diagnostics = new ArrayList<>();
			Evidence code = null;
			for (String path : rule.designCodePaths()) {
				code = choose(value(ifc, source, type, ontology, path, profile.occurrencePrecedence(), diagnostics), code);
				if (code != null) break;
			}
			if (code == null) {
				Evidence occurrenceCode = classification(ifc, source, ontology);
				Evidence typeCode = type == null ? null : classification(ifc, type, ontology);
				if (occurrenceCode != null && typeCode != null
						&& !occurrenceCode.rawValue().equals(typeCode.rawValue()))
					diagnostics.add("CONFLICTING_INPUT:IfcClassificationReference:chosen="
							+ profile.occurrencePrecedence());
				code = "type".equals(profile.occurrencePrecedence()) && typeCode != null ? typeCode
						: occurrenceCode != null ? occurrenceCode : typeCode;
			}
			if (code == null) diagnostics.add("MISSING_DESIGN_CODE");
			Map<String, Evidence> technical = new TreeMap<>();
			for (var field : rule.technicalPaths().entrySet()) {
				Evidence evidence = "@mappedMaterial".equals(field.getValue())
						? mappedMaterial(lbd, entry.getValue())
						: value(ifc, source, type, ontology, field.getValue(),
								profile.occurrencePrecedence(), diagnostics);
				if (evidence != null) technical.put(field.getKey(), evidence);
			}
			for (String required : rule.requiredTechnicalFields())
				if (!technical.containsKey(required)) diagnostics.add("MISSING_REQUIRED_ATTRIBUTE:" + required);
			Evidence quantity = "count".equals(rule.quantityPath())
					? new Evidence("1", "count:identifiable-occurrence", source.getURI(), "piece", "1", "piece")
					: value(ifc, source, type, ontology, rule.quantityPath(), profile.occurrencePrecedence(), diagnostics);
			if (quantity == null) diagnostics.add("MISSING_QUANTITY");
			else quantity = normalize(quantity, rule.quantityUnit(), diagnostics);
			String system = group(ifc, source, ontology, "IfcRelAssignsToGroup",
					"relatedObjects_IfcRelAssigns", "relatingGroup_IfcRelAssignsToGroup");
			String assembly = group(ifc, source, ontology, "IfcRelAggregates",
					"relatedObjects_IfcRelDecomposes", "relatingObject_IfcRelAggregates");
			String storey = storey(ifc, source, ontology, mapped);
			String apartment = profile.apartments().get(globalId);
			List<String> locations = locations(ifc, source, ontology, mapped, lbd, entry.getValue());
			String allocation = profile.allocations().get(globalId);
			Map<String, String> splits = new TreeMap<>();
			Map<String, BigDecimal> configuredSplits = profile.allocationSplits().get(globalId);
			if (configuredSplits != null && !configuredSplits.isEmpty()) {
				boolean valid = allocation == null && quantity != null && quantity.normalizedValue() != null
						&& configuredSplits.keySet().stream().allMatch(locations::contains)
						&& configuredSplits.values().stream().allMatch(value -> value != null && value.signum() > 0);
				if (valid) {
					BigDecimal sum = configuredSplits.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
					valid = sum.compareTo(new BigDecimal(quantity.normalizedValue())) == 0;
					if ("piece".equals(quantity.normalizedUnit())) valid = valid && configuredSplits.values().stream()
							.allMatch(value -> value.stripTrailingZeros().scale() <= 0);
				}
				if (valid) configuredSplits.forEach((location, amount) ->
						splits.put(location, amount.stripTrailingZeros().toPlainString()));
				else diagnostics.add("INVALID_ALLOCATION_SPLIT");
			}
			if (allocation != null && !locations.contains(allocation)) {
				diagnostics.add("INVALID_ALLOCATION"); allocation = null;
			}
			if (allocation == null && splits.isEmpty() && locations.size() == 1) allocation = locations.get(0);
			if (allocation == null && splits.isEmpty() && locations.size() > 1) diagnostics.add("AMBIGUOUS_ALLOCATION");
			if ((profile.groupingDimensions().contains("location") && allocation == null && splits.isEmpty())
					|| (profile.groupingDimensions().contains("system") && system == null)
					|| (profile.groupingDimensions().contains("storey") && storey == null)
					|| (profile.groupingDimensions().contains("apartment") && apartment == null))
				diagnostics.add("UNALLOCATED");
			String id = "urn:ifctolbd:ebom:" + revision.substring(0, 16) + ":" + globalId;
			String workPackage = profile.workPackages().get(globalId);
			if (profile.groupingDimensions().contains("work-package") && workPackage == null)
				diagnostics.add("UNALLOCATED");
			lines.add(new Line(id, entry.getValue().getURI(), globalId, ifcClass,
					type == null ? null : IfcMappingSupport.scalar(type, ontology, "name_IfcRoot"),
						code == null ? null : code.rawValue(), code,
						java.util.Collections.unmodifiableMap(new TreeMap<>(technical)), quantity,
						system, assembly, storey, apartment,
						locations, allocation, java.util.Collections.unmodifiableMap(new TreeMap<>(splits)),
						workPackage, List.copyOf(diagnostics)));
		}
		lines.sort(Comparator.comparing(Line::id));
		Set<String> assemblyIds = new LinkedHashSet<>();
		for (Line line : lines) if ("IfcElementAssembly".equals(line.ifcClass())) assemblyIds.add(line.globalId());
		List<Line> counted = new ArrayList<>();
		List<Line> visible = new ArrayList<>();
		for (Line line : lines) {
			boolean excluded = "parts".equals(profile.countingLevel())
					? assemblyIds.contains(line.globalId()) : assemblyIds.contains(line.assembly());
			if (excluded) {
				List<String> codes = new ArrayList<>(line.diagnostics());
				codes.add("EXCLUDED_BY_ASSEMBLY_COUNTING");
				line = new Line(line.id(), line.lbdIri(), line.globalId(), line.ifcClass(), line.type(),
						line.designCode(), line.designCodeEvidence(), line.technical(), line.quantity(),
						line.system(), line.assembly(), line.storey(), line.apartment(), line.locations(), line.allocation(),
						line.allocationSplits(), line.workPackage(), List.copyOf(codes));
			} else counted.add(line);
			visible.add(line);
		}
		// Keep every occurrence, including lines excluded from the take-off.
		List<Rollup> rollups = rollup(counted, profile.groupingDimensions(), revision);
		Map<String, Long> readiness = new TreeMap<>();
		for (Line line : visible) for (String code : line.diagnostics()) readiness.merge(code, 1L, Long::sum);
		return new EngineeringBom("1.0", profile.id(), profile.version(), request.getIfcFilename(),
				revision, List.copyOf(visible), rollups,
				java.util.Collections.unmodifiableMap(new TreeMap<>(readiness)));
	}

	private static Evidence choose(Evidence candidate, Evidence previous) { return previous == null ? candidate : previous; }
	private static String ifcClass(Resource source, IfcOWL ifc) {
		return source.listProperties(RDF.type).toList().stream().map(s -> s.getObject())
				.filter(RDFNode::isURIResource).map(n -> n.asResource().getLocalName())
				.filter(n -> n.startsWith("Ifc") && !n.endsWith("Type")).sorted().findFirst().orElse(null);
	}
	private static Resource relatedType(Model model, Resource occurrence, IfcOWL ifc) {
		for (Resource relation : IfcMappingSupport.instances(model, "IfcRelDefinesByType"))
			if (IfcMappingSupport.objectResources(relation, ifc, "relatedObjects_IfcRelDefines").contains(occurrence))
				return IfcMappingSupport.objectResource(relation, ifc, "relatingType_IfcRelDefinesByType");
		return null;
	}
	private static Evidence value(Model model, Resource occurrence, Resource type, IfcOWL ifc, String path,
			String precedence, List<String> diagnostics) {
		String[] parts = path.split("\\.", 2);
		if (parts.length != 2) throw new IllegalArgumentException("Expected PropertySet.Property or QuantitySet.Quantity: " + path);
		Evidence onOccurrence = fromObject(model, occurrence, ifc, parts[0], parts[1], path);
		Evidence onType = type == null ? null : fromObject(model, type, ifc, parts[0], parts[1], path);
		if (onOccurrence != null && onType != null && !onOccurrence.rawValue().equals(onType.rawValue()))
			diagnostics.add("CONFLICTING_INPUT:" + path + ":chosen=" + precedence);
		return "type".equals(precedence) && onType != null ? onType : onOccurrence != null ? onOccurrence : onType;
	}
	private static Evidence fromObject(Model model, Resource target, IfcOWL ifc, String setName,
			String fieldName, String path) {
		Set<Resource> sets = new LinkedHashSet<>(IfcMappingSupport.objectResources(target, ifc, "hasPropertySets_IfcTypeObject"));
		for (Resource relation : IfcMappingSupport.instances(model, "IfcRelDefinesByProperties")) {
			if (IfcMappingSupport.objectResources(relation, ifc, "relatedObjects_IfcRelDefines",
					"relatedObjects_IfcRelDefinesByProperties").contains(target))
				sets.addAll(IfcMappingSupport.objectResources(relation, ifc,
						"relatingPropertyDefinition_IfcRelDefinesByProperties"));
		}
		for (Resource set : sets) {
			if (!setName.equals(IfcMappingSupport.scalar(set, ifc, "name_IfcRoot"))) continue;
			for (Resource field : IfcMappingSupport.objectResources(set, ifc, "hasProperties_IfcPropertySet",
					"quantities_IfcElementQuantity")) {
				String name = IfcMappingSupport.scalar(field, ifc, "name_IfcProperty");
				if (name == null) name = IfcMappingSupport.scalar(field, ifc, "name_IfcPhysicalQuantity");
				if (!fieldName.equals(name)) continue;
				String raw = null;
				for (String key : List.of("nominalValue_IfcPropertySingleValue", "lengthValue_IfcQuantityLength",
						"areaValue_IfcQuantityArea", "volumeValue_IfcQuantityVolume", "countValue_IfcQuantityCount")) {
					raw = IfcMappingSupport.scalar(field, ifc, key);
					if (raw != null) break;
				}
				if (raw == null) continue;
				Resource unit = IfcMappingSupport.objectResource(field, ifc, "unit_IfcPropertySingleValue");
				if (unit == null) unit = IfcMappingSupport.objectResource(field, ifc, "unit_IfcPhysicalSimpleQuantity");
					boolean length = field.hasProperty(RDF.type, model.createResource(ifc.getIfcURI() + "IfcQuantityLength"));
					Resource nominal = IfcMappingSupport.objectResource(field, ifc, "nominalValue_IfcPropertySingleValue");
					if (nominal != null && nominal.hasProperty(RDF.type,
							model.createResource(ifc.getIfcURI() + "IfcLengthMeasure"))) length = true;
					if (length) {
						UnitResolver.LengthConversion conversion = unit == null
								? UnitResolver.fromProject(model, ifc).projectLengthConversion()
								: UnitResolver.explicitLengthConversion(unit, ifc);
						String code = conversion.sourceUnit().originalCode();
						String normalized = conversion.isResolved()
								? conversion.toMetres(new BigDecimal(raw)).stripTrailingZeros().toPlainString() : null;
						return new Evidence(raw, path, field.getURI(), code, normalized, normalized == null ? null : "m");
					}
					if (field.hasProperty(RDF.type, model.createResource(ifc.getIfcURI() + "IfcQuantityCount")))
						return new Evidence(raw, path, field.getURI(), "piece", raw, "piece");
					String unitCode = unit == null ? null : IfcMappingSupport.scalar(unit, ifc, "name_IfcSIUnit");
					return new Evidence(raw, path, field.getURI(), unitCode, null, null);
			}
		}
		return null;
	}
	private static Evidence classification(Model model, Resource occurrence, IfcOWL ifc) {
		for (Resource relation : IfcMappingSupport.instances(model, "IfcRelAssociatesClassification")) {
			if (!IfcMappingSupport.objectResources(relation, ifc, "relatedObjects_IfcRelAssociates").contains(occurrence)) continue;
			Resource reference = IfcMappingSupport.objectResource(relation, ifc,
					"relatingClassification_IfcRelAssociatesClassification");
			if (reference == null) continue;
			String code = IfcMappingSupport.scalar(reference, ifc, "identification_IfcExternalReference");
			if (code == null) code = IfcMappingSupport.scalar(reference, ifc, "itemReference_IfcExternalReference");
			if (code != null) {
				Resource dictionary = IfcMappingSupport.objectResource(reference, ifc,
						"referencedSource_IfcClassificationReference");
				String system = dictionary == null ? null : IfcMappingSupport.scalar(dictionary, ifc, "name_IfcClassification");
				String edition = dictionary == null ? null : IfcMappingSupport.scalar(dictionary, ifc, "edition_IfcClassification");
				String path = "IfcClassificationReference.identification"
						+ (system == null ? "" : "[system=" + system + "]")
						+ (edition == null ? "" : "[edition=" + edition + "]");
				return new Evidence(code, path, reference.getURI(), null, code, null);
			}
		}
		return null;
	}
	private static Evidence mappedMaterial(Model lbd, Resource element) {
		Resource mappedElement = lbd.getResource(element.getURI());
		Resource assignment = mappedElement.getPropertyResourceValue(IFCtoLBDMapping.materialAssignment);
		if (assignment == null) return null;
		Resource definition = assignment.getPropertyResourceValue(IFCtoLBDMapping.assignedMaterialDefinition);
		if (definition == null) return null;
		String label = definition.hasProperty(RDFS.label) ? definition.getProperty(RDFS.label).getString() : null;
		if (label == null) return null;
		return new Evidence(label, "mapped:materialAssignment.assignedMaterialDefinition", assignment.getURI(),
				null, label, null);
	}
	private static Evidence normalize(Evidence source, String targetUnit, List<String> diagnostics) {
		if (source.normalizedValue() != null) {
			if (!targetUnit.equals(source.normalizedUnit())) diagnostics.add("INCOMPATIBLE_UNIT");
			return source;
		}
		if (source.originalUnit() == null) {
			diagnostics.add("UNRESOLVED_UNIT"); return source;
		}
		try {
			BigDecimal value = new BigDecimal(source.rawValue());
			String unit = source.originalUnit() == null ? targetUnit : source.originalUnit();
			BigDecimal factor = switch (unit.toLowerCase(java.util.Locale.ROOT)) {
				case "piece", "pcs", "count" -> BigDecimal.ONE;
				case "m", "metre", "meter" -> BigDecimal.ONE;
				case "mm", "millimetre", "millimeter" -> new BigDecimal("0.001");
				case "cm", "centimetre", "centimeter" -> new BigDecimal("0.01");
				default -> null;
			};
			if (factor == null || !("m".equals(targetUnit) || "piece".equals(targetUnit))) {
				diagnostics.add("UNRESOLVED_UNIT"); return source;
			}
			if ("piece".equals(targetUnit) && !"piece".equals(unit)) {
				diagnostics.add("INCOMPATIBLE_UNIT"); return source;
			}
			if ("m".equals(targetUnit) && "piece".equals(unit)) {
				diagnostics.add("INCOMPATIBLE_UNIT"); return source;
			}
			return new Evidence(source.rawValue(), source.sourcePath(), source.sourceObject(), unit,
					value.multiply(factor).stripTrailingZeros().toPlainString(), targetUnit);
		} catch (NumberFormatException error) {
			diagnostics.add("INVALID_QUANTITY"); return source;
		}
	}
	private static String group(Model model, Resource target, IfcOWL ifc, String relationType,
			String relatedProperty, String parentProperty) {
		for (Resource relation : IfcMappingSupport.instances(model, relationType)) {
			if (!IfcMappingSupport.objectResources(relation, ifc, relatedProperty).contains(target)) continue;
			Resource parent = IfcMappingSupport.objectResource(relation, ifc, parentProperty);
			if (parent != null) return IfcMappingSupport.scalar(parent, ifc, "globalId_IfcRoot");
		}
		return null;
	}
	private static List<String> locations(Model ifc, Resource source, IfcOWL ontology,
			Map<Resource, Resource> mapped, Model model, Resource element) {
		Set<String> values = new LinkedHashSet<>();
		for (Resource relation : IfcMappingSupport.instances(ifc, "IfcRelContainedInSpatialStructure")) {
			if (!IfcMappingSupport.objectResources(relation, ontology, "relatedElements_IfcRelContainedInSpatialStructure")
					.contains(source)) continue;
			Resource parent = IfcMappingSupport.objectResource(relation, ontology,
					"relatingStructure_IfcRelContainedInSpatialStructure");
			if (parent != null) values.add(mapped.containsKey(parent) ? mapped.get(parent).getURI()
					: IfcMappingSupport.scalar(parent, ontology, "globalId_IfcRoot"));
		}
		for (Resource relation : IfcMappingSupport.instances(ifc, "IfcRelAssignsToGroup")) {
			if (!IfcMappingSupport.objectResources(relation, ontology, "relatedObjects_IfcRelAssigns").contains(source)) continue;
			Resource parent = IfcMappingSupport.objectResource(relation, ontology, "relatingGroup_IfcRelAssignsToGroup");
			if (parent != null && parent.hasProperty(RDF.type, ifc.createResource(ontology.getIfcURI() + "IfcZone")))
				values.add(mapped.containsKey(parent) ? mapped.get(parent).getURI()
						: IfcMappingSupport.scalar(parent, ontology, "globalId_IfcRoot"));
		}
		model.listStatements(null, null, element).forEachRemaining(statement -> {
			String name = statement.getPredicate().getLocalName();
			if (("hasElement".equals(name) || "containsElement".equals(name)) && statement.getSubject().isURIResource())
				values.add(statement.getSubject().getURI());
		});
		return values.stream().filter(java.util.Objects::nonNull).sorted().toList();
	}
	private static String storey(Model ifc, Resource source, IfcOWL ontology,
			Map<Resource, Resource> mapped) {
		for (Resource relation : IfcMappingSupport.instances(ifc, "IfcRelContainedInSpatialStructure")) {
			if (!IfcMappingSupport.objectResources(relation, ontology,
					"relatedElements_IfcRelContainedInSpatialStructure").contains(source)) continue;
			Resource parent = IfcMappingSupport.objectResource(relation, ontology,
					"relatingStructure_IfcRelContainedInSpatialStructure");
			if (parent != null && parent.hasProperty(RDF.type,
					ifc.createResource(ontology.getIfcURI() + "IfcBuildingStorey")))
				return mapped.containsKey(parent) ? mapped.get(parent).getURI()
						: IfcMappingSupport.scalar(parent, ontology, "globalId_IfcRoot");
		}
		return null;
	}
	private static List<Rollup> rollup(List<Line> lines, List<String> dimensions, String revision) {
		Map<RollupKey, List<Contribution>> groups = new TreeMap<>(
				Comparator.comparing(RollupKey::group).thenComparing(RollupKey::designCode)
						.thenComparing(RollupKey::variant).thenComparing(RollupKey::unit));
		for (Line line : lines) {
			if (line.quantity() == null || line.quantity().normalizedValue() == null || line.designCode() == null) continue;
			String group = dimensions.contains("work-package") ? line.workPackage()
					: dimensions.contains("apartment") ? line.apartment()
					: dimensions.contains("storey") ? line.storey()
					: dimensions.contains("system") ? line.system()
					: dimensions.contains("location") ? line.allocation() : "all";
			if (group == null) group = "unallocated";
			String variant = line.technical().entrySet().stream().sorted(Map.Entry.comparingByKey())
					.map(field -> field.getKey() + "=" + (field.getValue().normalizedValue() == null
							? field.getValue().rawValue() : field.getValue().normalizedValue()) + "@"
							+ (field.getValue().normalizedUnit() == null ? "raw" : field.getValue().normalizedUnit()))
					.reduce((left, right) -> left + ";" + right).orElse("");
			Map<String, String> contributions = dimensions.contains("location") && !line.allocationSplits().isEmpty()
					? line.allocationSplits() : Map.of(group, line.quantity().normalizedValue());
			for (var contribution : contributions.entrySet()) {
				RollupKey key = new RollupKey(contribution.getKey(), line.designCode(), variant,
						line.quantity().normalizedUnit());
				groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(
						new Contribution(line.id(), contribution.getValue()));
			}
		}
		List<Rollup> output = new ArrayList<>();
		for (var group : groups.entrySet()) {
			RollupKey key = group.getKey();
			BigDecimal total = group.getValue().stream().map(c -> new BigDecimal(c.amount()))
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			output.add(new Rollup("urn:ifctolbd:ebom-rollup:" + revision.substring(0, 16) + ":"
					+ shortHash(key.group().length() + ":" + key.group()
							+ key.designCode().length() + ":" + key.designCode()
							+ key.variant().length() + ":" + key.variant()
							+ key.unit().length() + ":" + key.unit()),
					key.group(), key.designCode(), key.variant(), key.unit(), total.stripTrailingZeros().toPlainString(),
						List.copyOf(group.getValue())));
		}
		return List.copyOf(output);
	}
	private static String shortHash(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
		} catch (Exception impossible) { throw new IllegalStateException(impossible); }
	}

	/** Writes a single deterministic archive for review and linked integration. */
	public void writeZip(Path path) throws IOException {
		writeZip(path, null);
	}

	public void writeZip(Path path, ManufacturingBom manufacturing) throws IOException {
		ObjectMapper mapper = new ObjectMapper();
		Map<String, byte[]> members = new TreeMap<>();
		members.put("ebom.json", mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(this));
		StringBuilder csv = new StringBuilder("id,lbdIri,globalId,ifcClass,designCode,designCodeSourcePath,rawQuantity,quantity,originalUnit,unit,quantitySourcePath,storey,apartment,allocation,allocationSplits,workPackage,technicalEvidence,diagnostics\n");
		for (Line line : occurrences) {
			for (String value : List.of(line.id(), line.lbdIri(), line.globalId(), line.ifcClass(),
					line.designCode() == null ? "" : line.designCode(),
					line.designCodeEvidence() == null ? "" : line.designCodeEvidence().sourcePath(),
					line.quantity() == null ? "" : line.quantity().rawValue(),
					line.quantity() == null || line.quantity().normalizedValue() == null ? "" : line.quantity().normalizedValue(),
					line.quantity() == null || line.quantity().originalUnit() == null ? "" : line.quantity().originalUnit(),
					line.quantity() == null || line.quantity().normalizedUnit() == null ? "" : line.quantity().normalizedUnit(),
					line.quantity() == null ? "" : line.quantity().sourcePath(),
					line.storey() == null ? "" : line.storey(),
					line.apartment() == null ? "" : line.apartment(),
					line.allocation() == null ? "" : line.allocation(),
					line.allocationSplits().toString(),
					line.workPackage() == null ? "" : line.workPackage(),
					line.technical().toString(), String.join(";", line.diagnostics())))
				csv.append('"').append(value.replace("\"", "\"\"")).append("\",");
			csv.setLength(csv.length() - 1); csv.append('\n');
		}
		members.put("ebom.csv", csv.toString().getBytes(StandardCharsets.UTF_8));
		StringBuilder rdf = new StringBuilder();
		for (Line line : occurrences) {
			typeTriple(rdf, line.id(), "EngineeringLine");
			resourceTriple(rdf, line.id(), "sourceOccurrence", line.lbdIri());
			literalTriple(rdf, line.id(), "globalId", line.globalId());
			literalTriple(rdf, line.id(), "ifcClass", line.ifcClass());
			literalTriple(rdf, line.id(), "designCode", line.designCode());
			literalTriple(rdf, line.id(), "allocation", line.allocation());
			for (var split : line.allocationSplits().entrySet()) {
				String splitId = line.id() + ":allocation:" + shortHash(split.getKey());
				resourceTriple(rdf, line.id(), "allocationSplit", splitId);
				literalTriple(rdf, splitId, "location", split.getKey());
				literalTriple(rdf, splitId, "amount", split.getValue());
			}
			literalTriple(rdf, line.id(), "storey", line.storey());
			literalTriple(rdf, line.id(), "apartment", line.apartment());
			literalTriple(rdf, line.id(), "workPackage", line.workPackage());
			if (line.designCodeEvidence() != null) evidenceTriples(rdf, line.id() + ":design-code",
					line.id(), "designCodeEvidence", line.designCodeEvidence());
			if (line.quantity() != null) evidenceTriples(rdf, line.id() + ":quantity",
					line.id(), "quantityEvidence", line.quantity());
			for (var field : line.technical().entrySet()) evidenceTriples(rdf,
					line.id() + ":technical:" + field.getKey(), line.id(), "technicalEvidence", field.getValue());
			for (String code : line.diagnostics()) literalTriple(rdf, line.id(), "readinessCode", code);
		}
		for (Rollup rollup : rollups) {
			literalTriple(rdf, rollup.id(), "group", rollup.group());
			literalTriple(rdf, rollup.id(), "quantity", rollup.quantity());
			literalTriple(rdf, rollup.id(), "unit", rollup.unit());
			for (Contribution contribution : rollup.contributions()) {
				String id = rollup.id() + ":contribution:"
						+ shortHash(contribution.occurrenceId());
				resourceTriple(rdf, rollup.id(), "hasContribution", id);
				resourceTriple(rdf, id, "sourceRequirement", contribution.occurrenceId());
				literalTriple(rdf, id, "amount", contribution.amount());
			}
		}
		members.put("ebom.nt", rdf.toString().getBytes(StandardCharsets.UTF_8));
		if (manufacturing != null) {
			members.put("mbom.json", mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(manufacturing));
			StringBuilder manufacturingCsv = new StringBuilder("id,state,designCode,engineeringQuantity,requiredQuantity,orderQuantity,unit,supplier,articleId,workPackage,requirements,sourceGlobalIds,approvalDecisionId,ruleId,ruleVersion\n");
			for (ManufacturingBom.Line line : manufacturing.lines()) {
				for (String value : List.of(line.id(), line.state(), line.designCode() == null ? "" : line.designCode(),
						line.engineeringQuantity() == null ? "" : line.engineeringQuantity(),
						line.requiredQuantity() == null ? "" : line.requiredQuantity(),
						line.orderQuantity() == null ? "" : line.orderQuantity(), line.unit() == null ? "" : line.unit(),
						line.supplier() == null ? "" : line.supplier(), line.articleId() == null ? "" : line.articleId(),
						line.workPackage() == null ? "" : line.workPackage(), String.join(";", line.requirementIds()),
						String.join(";", line.sourceGlobalIds()),
						line.approvalDecisionId() == null ? "" : line.approvalDecisionId(),
						line.ruleId() == null ? "" : line.ruleId(), line.ruleVersion() == null ? "" : line.ruleVersion()))
					manufacturingCsv.append('"').append(value.replace("\"", "\"\"")).append("\",");
				manufacturingCsv.setLength(manufacturingCsv.length() - 1); manufacturingCsv.append('\n');
			}
			members.put("mbom.csv", manufacturingCsv.toString().getBytes(StandardCharsets.UTF_8));
			StringBuilder manufacturingRdf = new StringBuilder();
			for (ManufacturingBom.Line line : manufacturing.lines()) {
				typeTriple(manufacturingRdf, line.id(), "ManufacturingLine");
				for (String requirement : line.requirementIds())
					resourceTriple(manufacturingRdf, line.id(), "fulfilsRequirement", requirement);
				for (String globalId : line.sourceGlobalIds())
					for (Line source : occurrences) if (globalId.equals(source.globalId()))
						resourceTriple(manufacturingRdf, line.id(), "sourceOccurrence", source.lbdIri());
				literalTriple(manufacturingRdf, line.id(), "state", line.state());
				literalTriple(manufacturingRdf, line.id(), "requiredQuantity", line.requiredQuantity());
				literalTriple(manufacturingRdf, line.id(), "orderQuantity", line.orderQuantity());
				literalTriple(manufacturingRdf, line.id(), "articleId", line.articleId());
				literalTriple(manufacturingRdf, line.id(), "ruleId", line.ruleId());
				literalTriple(manufacturingRdf, line.id(), "ruleVersion", line.ruleVersion());
			}
			members.put("mbom.nt", manufacturingRdf.toString().getBytes(StandardCharsets.UTF_8));
		}
		Map<String, Object> manifest = new LinkedHashMap<>();
		org.apache.jena.rdf.model.Model graph = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		try {
			org.apache.jena.riot.RDFDataMgr.read(graph,
					new java.io.ByteArrayInputStream(members.get("ebom.nt")), org.apache.jena.riot.Lang.NTRIPLES);
			if (manufacturing != null) org.apache.jena.riot.RDFDataMgr.read(graph,
					new java.io.ByteArrayInputStream(members.get("mbom.nt")), org.apache.jena.riot.Lang.NTRIPLES);
			ValidationStage.Result conformance = ValidationStage.validateResources(List.of("bom/shapes.ttl"), graph);
			manifest.put("rdfConformance", conformance.status());
			conformance.report().close();
		} finally { graph.close(); }
		manifest.put("schemaVersion", "1.0"); manifest.put("sourceRevision", sourceRevision);
		manifest.put("profileId", profileId); manifest.put("profileVersion", profileVersion);
		manifest.put("readiness", readiness);
		manifest.put("occurrenceCount", occurrences.size());
		manifest.put("rollupCount", rollups.size());
		List<String> memberNames = new ArrayList<>(members.keySet());
		memberNames.add("manifest.json");
		manifest.put("members", memberNames.stream().sorted().toList());
		if (manufacturing != null) {
			manifest.put("catalogueVersion", manufacturing.catalogueVersion());
			manifest.put("manufacturingLineCount", manufacturing.lines().size());
			Map<String, Long> states = new TreeMap<>();
			manufacturing.lines().forEach(line -> states.merge(line.state(), 1L, Long::sum));
			manifest.put("manufacturingStates", states);
			manifest.put("ruleVersions", manufacturing.lines().stream()
					.filter(line -> line.ruleId() != null).map(line -> line.ruleId() + "@" + line.ruleVersion())
					.distinct().sorted().toList());
			manifest.put("manufacturingDiagnostics", manufacturing.diagnostics());
		}
		members.put("manifest.json", mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
			for (var member : members.entrySet()) {
				ZipEntry entry = new ZipEntry(member.getKey()); entry.setTime(0L);
				zip.putNextEntry(entry); zip.write(member.getValue()); zip.closeEntry();
			}
		}
	}

	private static void evidenceTriples(StringBuilder rdf, String id, String parent, String predicate,
			Evidence evidence) {
		resourceTriple(rdf, parent, predicate, id);
		literalTriple(rdf, id, "rawValue", evidence.rawValue());
		literalTriple(rdf, id, "sourcePath", evidence.sourcePath());
		if (evidence.sourceObject() != null) resourceTriple(rdf, id, "sourceObject", evidence.sourceObject());
		literalTriple(rdf, id, "originalUnit", evidence.originalUnit());
		literalTriple(rdf, id, "normalizedValue", evidence.normalizedValue());
		literalTriple(rdf, id, "normalizedUnit", evidence.normalizedUnit());
	}
	private static void resourceTriple(StringBuilder output, String subject, String predicate, String object) {
		output.append('<').append(subject).append("> <https://w3id.org/ifctolbd/bom#")
				.append(predicate).append("> <").append(object).append("> .\n");
	}
	private static void typeTriple(StringBuilder output, String subject, String type) {
		output.append('<').append(subject).append("> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> ")
				.append("<https://w3id.org/ifctolbd/bom#").append(type).append("> .\n");
	}
	private static void literalTriple(StringBuilder output, String subject, String predicate, String value) {
		if (value == null) return;
		output.append('<').append(subject).append("> <https://w3id.org/ifctolbd/bom#")
				.append(predicate).append("> \"").append(value.replace("\\", "\\\\")
						.replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r"))
				.append("\" .\n");
	}
}
