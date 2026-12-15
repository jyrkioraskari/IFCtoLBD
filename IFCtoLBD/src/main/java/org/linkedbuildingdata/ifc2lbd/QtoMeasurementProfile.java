package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParser;

/** Restricted, versioned local rules for supplied room-facing planar patches. */
public record QtoMeasurementProfile(String id, String version, boolean illustrative,
		String quantityDefinition, String unitIri, List<String> applicableIfcClasses,
		BigDecimal openingThresholdSquareMetres, OpeningComparator openingComparator,
		RevealTreatment revealTreatment, String allocation, List<String> sourcePrecedence,
		QtoReconciler.Tolerance tolerance, int displayDecimals) {
	private static final int MAX_BYTES = 64 * 1024;
	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
	private static final Set<String> FIELDS = Set.of("schemaVersion", "id", "version", "illustrative",
			"quantityDefinition", "unitIri", "applicableIfcClasses", "openingThresholdSquareMetres",
			"openingComparator", "revealTreatment", "allocation", "sourcePrecedence",
			"tolerance", "displayDecimals");
	public enum OpeningComparator { GREATER_THAN, GREATER_OR_EQUAL }
	public enum RevealTreatment { INCLUDE_SUPPLIED, EXCLUDE }

	public QtoMeasurementProfile {
		applicableIfcClasses = List.copyOf(applicableIfcClasses);
		sourcePrecedence = List.copyOf(sourcePrecedence);
		if (id == null || !id.matches("[a-z][a-z0-9-]*"))
			throw new IllegalArgumentException("Invalid profile id");
		if (version == null || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+"))
			throw new IllegalArgumentException("Profile version must be major.minor.patch");
		if (!"room-facing-net-area".equals(quantityDefinition))
			throw new IllegalArgumentException("Unsupported quantityDefinition: " + quantityDefinition);
		if (!(UnitResolver.QUDT_UNIT + "M2").equals(unitIri))
			throw new IllegalArgumentException("Room patch unitIri must be QUDT M2");
		if (openingThresholdSquareMetres == null || openingThresholdSquareMetres.signum() < 0)
			throw new IllegalArgumentException("Opening threshold must be nonnegative");
		if (openingComparator == null || revealTreatment == null || tolerance == null)
			throw new IllegalArgumentException("Comparator, reveal treatment and tolerance are required");
		if (!"PER_ROOM_FACE".equals(allocation))
			throw new IllegalArgumentException("Unsupported allocation: " + allocation);
		if (displayDecimals < 0 || displayDecimals > 12)
			throw new IllegalArgumentException("displayDecimals must be from 0 to 12");
		if (applicableIfcClasses.isEmpty() || applicableIfcClasses.stream()
				.anyMatch(value -> !Set.of("IfcWall", "IfcWallStandardCase").contains(value))
				|| new HashSet<>(applicableIfcClasses).size() != applicableIfcClasses.size())
			throw new IllegalArgumentException("Unsupported or duplicate applicableIfcClasses");
		if (sourcePrecedence.isEmpty() || sourcePrecedence.stream()
				.anyMatch(value -> !Set.of("VERIFIED_IFC_BOUNDARY", "SUPPLIED_PLANAR_PATCH").contains(value))
				|| new HashSet<>(sourcePrecedence).size() != sourcePrecedence.size())
			throw new IllegalArgumentException("Unsupported or duplicate sourcePrecedence");
	}

	public boolean deductOpening(BigDecimal clippedAreaSquareMetres) {
		if (clippedAreaSquareMetres == null || clippedAreaSquareMetres.signum() < 0)
			throw new IllegalArgumentException("Clipped opening area must be nonnegative");
		int order = clippedAreaSquareMetres.compareTo(openingThresholdSquareMetres);
		return openingComparator == OpeningComparator.GREATER_THAN ? order > 0 : order >= 0;
	}

	public static QtoMeasurementProfile load(Path path) throws IOException {
		if (path == null || !Files.isRegularFile(path))
			throw new IllegalArgumentException("Profile must be a local regular file");
		try (InputStream input = Files.newInputStream(path)) {
			byte[] bytes = input.readNBytes(MAX_BYTES + 1);
			if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Profile exceeds 64 KiB");
			return parse(bytes);
		}
	}

	/** Built-in profiles contain examples, not claims of contractual compliance. */
	public static QtoMeasurementProfile builtIn(String id) {
		if (!"physical-v1".equals(id) && !"illustrative-finish-v1".equals(id))
			throw new IllegalArgumentException("Unknown QTO profile: " + id);
		String resource = "/qto/profiles/" + id + ".json";
		try (InputStream input = QtoMeasurementProfile.class.getResourceAsStream(resource)) {
			if (input == null) throw new IllegalStateException("Built-in QTO profile is missing: " + id);
			byte[] bytes = input.readNBytes(MAX_BYTES + 1);
			if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Profile exceeds 64 KiB");
			return parse(bytes);
		} catch (IOException failure) {
			throw new IllegalStateException("Cannot read built-in QTO profile: " + id, failure);
		}
	}

	public static QtoMeasurementProfile parse(byte[] bytes) {
		if (bytes == null || bytes.length > MAX_BYTES)
			throw new IllegalArgumentException("Profile must be at most 64 KiB");
		try {
			JsonNode root = JSON.readTree(bytes);
			if (root == null || !root.isObject()) throw new IllegalArgumentException("Profile must be a JSON object");
			checkFields(root, FIELDS, "profile");
			if (!"1.0".equals(string(root, "schemaVersion")))
				throw new IllegalArgumentException("Unsupported QTO profile schemaVersion; expected 1.0");
			String id = string(root, "id");
			if (!id.matches("[a-z][a-z0-9-]*")) throw new IllegalArgumentException("Invalid profile id");
			String version = string(root, "version");
			if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+"))
				throw new IllegalArgumentException("Profile version must be major.minor.patch");
			JsonNode illustrativeNode = required(root, "illustrative");
			if (!illustrativeNode.isBoolean()) throw new IllegalArgumentException("illustrative must be boolean");
			String definition = string(root, "quantityDefinition");
			if (!"room-facing-net-area".equals(definition))
				throw new IllegalArgumentException("Unsupported quantityDefinition: " + definition);
			String unit = string(root, "unitIri");
			if (!(UnitResolver.QUDT_UNIT + "M2").equals(unit))
				throw new IllegalArgumentException("Room patch unitIri must be QUDT M2");
			List<String> classes = strings(root, "applicableIfcClasses", Set.of("IfcWall", "IfcWallStandardCase"));
			BigDecimal threshold = decimal(root, "openingThresholdSquareMetres");
			if (threshold.signum() < 0) throw new IllegalArgumentException("Opening threshold must be nonnegative");
			OpeningComparator comparator = enumValue(OpeningComparator.class,
					string(root, "openingComparator"), "openingComparator");
			RevealTreatment reveal = enumValue(RevealTreatment.class,
					string(root, "revealTreatment"), "revealTreatment");
			String allocation = string(root, "allocation");
			if (!"PER_ROOM_FACE".equals(allocation))
				throw new IllegalArgumentException("Unsupported allocation: " + allocation);
			List<String> precedence = strings(root, "sourcePrecedence",
					Set.of("VERIFIED_IFC_BOUNDARY", "SUPPLIED_PLANAR_PATCH"));
			JsonNode tolerance = required(root, "tolerance");
			if (!tolerance.isObject()) throw new IllegalArgumentException("tolerance must be an object");
			checkFields(tolerance, Set.of("absolute", "relative"), "tolerance");
			var limits = new QtoReconciler.Tolerance(decimal(tolerance, "absolute"),
					decimal(tolerance, "relative"));
			JsonNode decimals = required(root, "displayDecimals");
			if (!decimals.isInt() || decimals.intValue() < 0 || decimals.intValue() > 12)
				throw new IllegalArgumentException("displayDecimals must be an integer from 0 to 12");
			return new QtoMeasurementProfile(id, version, illustrativeNode.booleanValue(),
					definition, unit, classes, threshold, comparator, reveal, allocation,
					precedence, limits, decimals.intValue());
		} catch (IOException invalid) {
			throw new IllegalArgumentException("Invalid QTO profile JSON: " + invalid.getMessage(), invalid);
		}
	}

	private static void checkFields(JsonNode node, Set<String> allowed, String object) {
		var iterator = node.fieldNames();
		while (iterator.hasNext()) {
			String field = iterator.next();
			if (!allowed.contains(field)) throw new IllegalArgumentException("Unknown " + object + " rule: " + field);
		}
		for (String field : allowed)
			if (!node.has(field)) throw new IllegalArgumentException("Missing " + object + " field: " + field);
	}

	private static JsonNode required(JsonNode node, String field) {
		JsonNode value = node.get(field);
		if (value == null || value.isNull()) throw new IllegalArgumentException("Missing profile field: " + field);
		return value;
	}

	private static String string(JsonNode node, String field) {
		JsonNode value = required(node, field);
		if (!value.isTextual() || value.textValue().isBlank())
			throw new IllegalArgumentException(field + " must be nonblank text");
		return value.textValue();
	}

	private static BigDecimal decimal(JsonNode node, String field) {
		String lexical = string(node, field);
		if (!lexical.matches("[0-9]+(\\.[0-9]+)?"))
			throw new IllegalArgumentException(field + " must be a nonnegative decimal string");
		try { return new BigDecimal(lexical); }
		catch (NumberFormatException invalid) {
			throw new IllegalArgumentException(field + " must be a decimal string", invalid);
		}
	}

	private static List<String> strings(JsonNode node, String field, Set<String> allowed) {
		JsonNode values = required(node, field);
		if (!values.isArray() || values.isEmpty())
			throw new IllegalArgumentException(field + " must be a nonempty array");
		List<String> result = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (JsonNode value : values) {
			if (!value.isTextual() || !allowed.contains(value.textValue()))
				throw new IllegalArgumentException("Unsupported " + field + " value: " + value);
			if (!seen.add(value.textValue()))
				throw new IllegalArgumentException("Duplicate " + field + " value: " + value.textValue());
			result.add(value.textValue());
		}
		return List.copyOf(result);
	}

	private static <E extends Enum<E>> E enumValue(Class<E> type, String value, String field) {
		try { return Enum.valueOf(type, value); }
		catch (IllegalArgumentException invalid) {
			throw new IllegalArgumentException("Unsupported " + field + ": " + value, invalid);
		}
	}
}
