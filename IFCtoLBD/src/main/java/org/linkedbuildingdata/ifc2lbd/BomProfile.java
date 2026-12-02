package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Versioned, project-owned rules for an engineering take-off. */
public record BomProfile(String schemaVersion, String id, String version, List<Item> items,
		List<String> groupingDimensions, String occurrencePrecedence, String countingLevel,
		Map<String, String> allocations, Map<String, BigDecimal> technicalTolerances,
		Set<String> allowedSuppliers, Map<String, String> workPackages,
		Map<String, String> apartments, Map<String, Map<String, BigDecimal>> allocationSplits) {
	public record Item(String ifcClass, List<String> designCodePaths, Map<String, String> technicalPaths,
			String quantityPath, String quantityUnit, List<String> requiredTechnicalFields) {
		public Item {
			designCodePaths = designCodePaths == null ? List.of() : List.copyOf(designCodePaths);
			technicalPaths = technicalPaths == null ? Map.of() : Map.copyOf(technicalPaths);
			requiredTechnicalFields = requiredTechnicalFields == null ? List.of()
					: List.copyOf(requiredTechnicalFields);
		}
	}

	public BomProfile {
		if (!"1.0".equals(schemaVersion)) throw new IllegalArgumentException("Unsupported BOM profile schema: " + schemaVersion);
		if (id == null || id.isBlank() || version == null || version.isBlank())
			throw new IllegalArgumentException("BOM profile id and version are required");
		items = List.copyOf(items);
		if (items.isEmpty()) throw new IllegalArgumentException("BOM profile has no IFC classes");
		groupingDimensions = groupingDimensions == null ? List.of() : List.copyOf(groupingDimensions);
		for (String dimension : groupingDimensions)
			if (!Set.of("system", "location", "storey", "apartment", "work-package").contains(dimension))
				throw new IllegalArgumentException("Unsupported grouping dimension: " + dimension);
		countingLevel = countingLevel == null ? "parts" : countingLevel;
		allocations = allocations == null ? Map.of() : Map.copyOf(allocations);
		technicalTolerances = technicalTolerances == null ? Map.of() : Map.copyOf(technicalTolerances);
		allowedSuppliers = allowedSuppliers == null ? Set.of() : Set.copyOf(allowedSuppliers);
		workPackages = workPackages == null ? Map.of() : Map.copyOf(workPackages);
		apartments = apartments == null ? Map.of() : Map.copyOf(apartments);
		allocationSplits = allocationSplits == null ? Map.of() : Map.copyOf(allocationSplits);
		technicalTolerances.forEach((field, tolerance) -> {
			if (tolerance.signum() < 0) throw new IllegalArgumentException("Negative tolerance: " + field);
		});
		if (occurrencePrecedence == null || !Set.of("occurrence", "type").contains(occurrencePrecedence))
			throw new IllegalArgumentException("occurrencePrecedence must be occurrence or type");
		if (!Set.of("parts", "assembly").contains(countingLevel))
			throw new IllegalArgumentException("countingLevel must be parts or assembly");
		Set<String> classes = new java.util.HashSet<>();
		for (Item item : items) {
			if (item.ifcClass() == null || !item.ifcClass().startsWith("Ifc"))
				throw new IllegalArgumentException("Invalid IFC class in BOM profile");
			if (!classes.add(item.ifcClass())) throw new IllegalArgumentException("Duplicate IFC class: " + item.ifcClass());
			if (item.quantityPath() == null || item.quantityPath().isBlank())
				throw new IllegalArgumentException("quantityPath is required for " + item.ifcClass());
			if (item.quantityUnit() == null || !Set.of("m", "piece").contains(item.quantityUnit()))
				throw new IllegalArgumentException("quantityUnit must be m or piece for " + item.ifcClass());
			for (String path : item.designCodePaths()) requirePath(path);
			item.technicalPaths().forEach((field, path) -> {
				if (!field.matches("[A-Za-z][A-Za-z0-9_-]*"))
					throw new IllegalArgumentException("Invalid technical field: " + field);
				requirePath(path);
			});
			if (!"count".equals(item.quantityPath())) requirePath(item.quantityPath());
		}
	}

	private static void requirePath(String path) {
		if ("@mappedMaterial".equals(path)) return;
		if (path == null || !path.matches("[^.]+\\.[^.]+"))
			throw new IllegalArgumentException("Expected PropertySet.Property path: " + path);
	}

	public static BomProfile read(Path path) throws IOException {
		return new ObjectMapper().readValue(path.toFile(), BomProfile.class);
	}
}
