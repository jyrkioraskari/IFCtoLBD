package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Offline, reviewable M-BOM proposal. Procurement actions are outside this model. */
public record ManufacturingBom(String schemaVersion, String sourceRevision, String catalogueVersion,
		List<Line> lines, List<String> diagnostics) {
	public record Catalogue(String schemaVersion, String version, String packRoundingScope, List<Article> articles) {
		public Catalogue {
			if (!"1.0".equals(schemaVersion) || version == null || version.isBlank())
				throw new IllegalArgumentException("Unsupported or unversioned catalogue");
			articles = List.copyOf(articles);
			packRoundingScope = packRoundingScope == null ? "requirement" : packRoundingScope;
			if (!Set.of("requirement", "work-package").contains(packRoundingScope))
				throw new IllegalArgumentException("packRoundingScope must be requirement or work-package");
			Set<String> keys = new HashSet<>();
			for (Article article : articles) {
				if (article.supplier() == null || article.supplier().isBlank() || article.articleId() == null
						|| article.articleId().isBlank() || article.designCode() == null || article.unit() == null)
					throw new IllegalArgumentException("Catalogue article requires supplier, articleId, designCode and unit");
				if (!keys.add(article.supplier() + "\u0000" + article.articleId()))
					throw new IllegalArgumentException("Duplicate catalogue article: " + article.articleId());
				if (article.packSize() != null && article.packSize().signum() <= 0)
					throw new IllegalArgumentException("packSize must be positive");
			}
		}
		public static Catalogue read(Path path) throws IOException {
			return new ObjectMapper().readValue(path.toFile(), Catalogue.class);
		}
	}
	public record Article(String supplier, String articleId, String gtin, String designCode,
			Map<String, String> technical, Map<String, String> technicalUnits, String unit,
			BigDecimal packSize) {
		public Article {
			technical = technical == null ? Map.of() : Map.copyOf(technical);
			technicalUnits = technicalUnits == null ? Map.of() : Map.copyOf(technicalUnits);
		}
	}
	public record Approval(String sourceRevision, String requirementId, String supplier, String articleId,
			String decisionId, String reviewer) { }
	/** A reviewed external fabrication requirement linked to one or more E-BOM lines. */
	public record FabricationLine(String sourceRevision, String decisionId, String reviewer,
			List<String> requirementIds, String workPackage, String supplier, String articleId,
			String requiredQuantity, String unit) {
		public FabricationLine {
			requirementIds = requirementIds == null ? List.of() : List.copyOf(requirementIds);
		}
	}
	public record Approvals(String schemaVersion, List<Approval> decisions, List<FabricationLine> fabricationLines) {
		public Approvals {
			decisions = decisions == null ? List.of() : List.copyOf(decisions);
			fabricationLines = fabricationLines == null ? List.of() : List.copyOf(fabricationLines);
		}
		public static Approvals read(Path path) throws IOException {
			Approvals value = new ObjectMapper().readValue(path.toFile(), Approvals.class);
			if (!"1.0".equals(value.schemaVersion())) throw new IllegalArgumentException("Unsupported approval schema");
			return value;
		}
	}
	public record SupportRule(String id, String version, String bendGlobalId, String leftHostGlobalId,
			String rightHostGlobalId, String designCode) {
		public SupportRule {
			if (id == null || id.isBlank() || version == null || version.isBlank()
					|| designCode == null || designCode.isBlank())
				throw new IllegalArgumentException("Support rule requires id, version and designCode");
		}
	}
	public record Rules(String schemaVersion, List<SupportRule> supports) {
		public static Rules read(Path path) throws IOException {
			Rules value = new ObjectMapper().readValue(path.toFile(), Rules.class);
			if (!"1.0".equals(value.schemaVersion())) throw new IllegalArgumentException("Unsupported rules schema");
			return value;
		}
	}
	public record Line(String id, List<String> requirementIds, String workPackage, String designCode,
			String engineeringQuantity, String requiredQuantity, String orderQuantity, String unit,
			String state, List<String> candidateArticleIds, String supplier, String articleId,
			String gtin, String approvalDecisionId, String reviewer, String ruleId, String ruleVersion,
			List<String> sourceGlobalIds, String packFactor, String reviewStatus) { }
	private record PackageKey(String workPackage, String supplier, String articleId, String unit) { }

	public static ManufacturingBom enrich(EngineeringBom engineering, Catalogue catalogue,
			Approvals approvals, Rules rules) {
		return enrich(engineering, catalogue, approvals, rules, Map.of(), Set.of());
	}

	public static ManufacturingBom enrich(EngineeringBom engineering, Catalogue catalogue,
			Approvals approvals, Rules rules, Map<String, BigDecimal> tolerances,
			Set<String> allowedSuppliers) {
		List<String> diagnostics = new ArrayList<>();
		List<Line> lines = new ArrayList<>();
		String revisionKey = engineering.sourceRevision().substring(0, Math.min(16,
				engineering.sourceRevision().length()));
		Map<String, Approval> decisions = new HashMap<>();
		Map<String, EngineeringBom.Line> requirementsById = new HashMap<>();
		engineering.occurrences().forEach(line -> requirementsById.put(line.id(), line));
		Map<String, FabricationLine> fabricated = new HashMap<>();
		Set<String> conflictingFabrication = new HashSet<>();
		if (approvals != null) for (FabricationLine fabrication : approvals.fabricationLines()) {
			if (!engineering.sourceRevision().equals(fabrication.sourceRevision())) {
				diagnostics.add("STALE_FABRICATION:" + fabrication.decisionId()); continue;
			}
			if (fabrication.decisionId() == null || fabrication.decisionId().isBlank()
					|| fabrication.reviewer() == null || fabrication.reviewer().isBlank()
					|| fabrication.requirementIds().isEmpty() || fabrication.requiredQuantity() == null
					|| fabrication.unit() == null) {
				diagnostics.add("INCOMPLETE_FABRICATION:" + fabrication.decisionId()); continue;
			}
			if (fabrication.requirementIds().stream().anyMatch(id -> !requirementsById.containsKey(id))) {
				diagnostics.add("MISSING_FABRICATION_REQUIREMENT:" + fabrication.decisionId()); continue;
			}
			if (fabrication.requirementIds().stream().anyMatch(id -> {
				EngineeringBom.Line line = requirementsById.get(id);
				return line.quantity() == null || line.quantity().normalizedValue() == null
						|| line.diagnostics().contains("EXCLUDED_BY_ASSEMBLY_COUNTING")
						|| !fabrication.unit().equals(line.quantity().normalizedUnit());
			})) {
				diagnostics.add("INCOMPATIBLE_FABRICATION_UNIT:" + fabrication.decisionId()); continue;
			}
			try {
				if (new BigDecimal(fabrication.requiredQuantity()).signum() <= 0) {
					diagnostics.add("INVALID_FABRICATION_QUANTITY:" + fabrication.decisionId()); continue;
				}
			} catch (NumberFormatException error) {
				diagnostics.add("INVALID_FABRICATION_QUANTITY:" + fabrication.decisionId()); continue;
			}
			FabricationLine previous = fabricated.putIfAbsent(fabrication.decisionId(), fabrication);
			if (previous != null && !previous.equals(fabrication)) {
				conflictingFabrication.add(fabrication.decisionId());
				diagnostics.add("AMBIGUOUS_FABRICATION:" + fabrication.decisionId());
			}
		}
		conflictingFabrication.forEach(fabricated::remove);
		Map<String, Long> fabricationReferences = new HashMap<>();
		fabricated.values().forEach(line -> line.requirementIds().stream().distinct()
				.forEach(id -> fabricationReferences.merge(id, 1L, Long::sum)));
		Set<String> ambiguousReferences = new HashSet<>();
		fabricationReferences.forEach((id, count) -> {
			if (count > 1) { ambiguousReferences.add(id); diagnostics.add("AMBIGUOUS_FABRICATION_REQUIREMENT:" + id); }
		});
		fabricated.values().removeIf(line -> line.requirementIds().stream().anyMatch(ambiguousReferences::contains));
		Set<String> fabricatedRequirements = new HashSet<>();
		fabricated.values().forEach(line -> fabricatedRequirements.addAll(line.requirementIds()));
		Set<String> conflictingDecisions = new HashSet<>();
		if (approvals != null) for (Approval approval : approvals.decisions()) {
			if (approval.decisionId() == null || approval.decisionId().isBlank()
					|| approval.reviewer() == null || approval.reviewer().isBlank()) {
				diagnostics.add("INCOMPLETE_APPROVAL:" + approval.requirementId()); continue;
			}
			if (!engineering.sourceRevision().equals(approval.sourceRevision())) {
				diagnostics.add("STALE_APPROVAL:" + approval.requirementId()); continue;
			}
			Approval previous = decisions.putIfAbsent(approval.requirementId(), approval);
			if (previous != null && !previous.equals(approval)) {
				diagnostics.add("AMBIGUOUS_APPROVAL:" + approval.requirementId());
				conflictingDecisions.add(approval.requirementId());
			}
		}
		conflictingDecisions.forEach(decisions::remove);
		Set<String> seen = new HashSet<>();
		for (EngineeringBom.Line requirement : engineering.occurrences()) {
			seen.add(requirement.id());
			if (fabricatedRequirements.contains(requirement.id())) {
				if (decisions.containsKey(requirement.id()))
					diagnostics.add("SELECTION_REPLACED_BY_FABRICATION:" + requirement.id());
				continue;
			}
			if (requirement.diagnostics().contains("EXCLUDED_BY_ASSEMBLY_COUNTING")) {
				if (decisions.containsKey(requirement.id())) diagnostics.add("APPROVAL_EXCLUDED_REQUIREMENT:" + requirement.id());
				continue;
			}
			String unit = requirement.quantity() == null ? null : requirement.quantity().normalizedUnit();
			String quantity = requirement.quantity() == null ? null : requirement.quantity().normalizedValue();
			boolean incomplete = requirement.diagnostics().stream().anyMatch(code ->
					code.startsWith("MISSING_") || code.startsWith("UNRESOLVED_")
							|| code.startsWith("INVALID_") || code.startsWith("CONFLICTING_"));
			List<Article> candidates = catalogue.articles().stream()
					.filter(article -> article.designCode().equals(requirement.designCode()))
					.filter(article -> allowedSuppliers.isEmpty() || allowedSuppliers.contains(article.supplier()))
					.filter(article -> unit != null && unit.equals(article.unit()))
					.filter(article -> compatible(requirement.technical(), article, tolerances))
					.sorted(Comparator.comparing(Article::supplier).thenComparing(Article::articleId)).toList();
			Approval decision = decisions.get(requirement.id());
			Article selected = decision == null ? null : candidates.stream()
					.filter(article -> article.supplier().equals(decision.supplier())
							&& article.articleId().equals(decision.articleId())).findFirst().orElse(null);
			if (decision != null && selected == null) diagnostics.add("INVALID_APPROVAL:" + requirement.id());
			String state = conflictingDecisions.contains(requirement.id()) ? "ambiguous"
					: selected != null ? "approved" : incomplete || candidates.isEmpty() ? "unresolved"
					: candidates.size() == 1 ? "proposed" : "ambiguous";
			Article proposed = selected != null ? selected
					: !conflictingDecisions.contains(requirement.id()) && !incomplete && candidates.size() == 1
					? candidates.get(0) : null;
			String order = proposed == null || quantity == null ? null : round(quantity, proposed.packSize());
			List<String> sources = new ArrayList<>();
			sources.add(requirement.globalId());
			EngineeringBom.Evidence host = requirement.technical().get("hostGlobalId");
			if (host != null) sources.add(host.rawValue());
			lines.add(new Line("urn:ifctolbd:mbom:" + revisionKey + ":"
					+ requirement.id().substring(requirement.id().lastIndexOf(':') + 1),
					List.of(requirement.id()), requirement.workPackage(), requirement.designCode(), quantity, quantity, order,
					unit, state, candidates.stream().map(a -> a.supplier() + ":" + a.articleId()).toList(),
					proposed == null ? null : proposed.supplier(), proposed == null ? null : proposed.articleId(),
					proposed == null ? null : proposed.gtin(), selected == null ? null : decision.decisionId(),
					selected == null ? null : decision.reviewer(), null, null, List.copyOf(sources),
					proposed == null || proposed.packSize() == null ? null : proposed.packSize().toPlainString(),
					selected == null ? "needs-review" : "reviewed"));
		}
		for (String id : decisions.keySet()) if (!seen.contains(id)) diagnostics.add("MISSING_REQUIREMENT:" + id);
		for (FabricationLine fabrication : fabricated.values()) {
			List<EngineeringBom.Line> sources = fabrication.requirementIds().stream()
					.map(requirementsById::get).toList();
			BigDecimal engineeringQuantity = sources.stream()
					.map(line -> new BigDecimal(line.quantity().normalizedValue()))
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			String id = "urn:ifctolbd:mbom:" + revisionKey + ":fabrication:"
					+ java.util.UUID.nameUUIDFromBytes(fabrication.decisionId().getBytes(StandardCharsets.UTF_8));
			lines.add(new Line(id, fabrication.requirementIds().stream().distinct().sorted().toList(),
					fabrication.workPackage(), null, engineeringQuantity.stripTrailingZeros().toPlainString(),
					fabrication.requiredQuantity(), null, fabrication.unit(), "approved", List.of(),
					fabrication.supplier(), fabrication.articleId(), null, fabrication.decisionId(),
					fabrication.reviewer(), null, null,
					sources.stream().map(EngineeringBom.Line::globalId).distinct().sorted().toList(),
					null, "reviewed"));
		}
		if (rules != null) for (SupportRule rule : rules.supports()) {
			Set<String> sourceIds = new HashSet<>();
			engineering.occurrences().forEach(line -> sourceIds.add(line.globalId()));
			if (rule.leftHostGlobalId() == null || rule.rightHostGlobalId() == null
					|| !sourceIds.contains(rule.bendGlobalId()) || !sourceIds.contains(rule.leftHostGlobalId())
					|| !sourceIds.contains(rule.rightHostGlobalId())) {
				diagnostics.add("MISSING_SUPPORT_CONTEXT:" + rule.bendGlobalId()); continue;
			}
			String workPackage = engineering.occurrences().stream()
					.filter(line -> rule.bendGlobalId().equals(line.globalId()))
					.filter(line -> line.workPackage() != null)
					.map(EngineeringBom.Line::workPackage).findFirst().orElse(null);
			for (String side : List.of(rule.leftHostGlobalId(), rule.rightHostGlobalId())) {
				String id = "urn:ifctolbd:mbom:" + revisionKey + ":support:" + rule.id() + ":"
						+ rule.bendGlobalId() + ":" + side;
				if (lines.stream().anyMatch(line -> line.sourceGlobalIds().contains(side)
						&& rule.designCode().equals(line.designCode()))) continue;
				List<Article> candidates = catalogue.articles().stream()
						.filter(a -> rule.designCode().equals(a.designCode()) && "piece".equals(a.unit()))
						.filter(a -> allowedSuppliers.isEmpty() || allowedSuppliers.contains(a.supplier())).toList();
				Article proposal = candidates.size() == 1 ? candidates.get(0) : null;
				List<String> requirements = engineering.occurrences().stream()
						.filter(line -> rule.bendGlobalId().equals(line.globalId()) || side.equals(line.globalId()))
						.map(EngineeringBom.Line::id).distinct().sorted().toList();
				lines.add(new Line(id, requirements, workPackage, rule.designCode(), "0", "1",
						proposal == null ? null : round("1", proposal.packSize()), "piece",
						proposal == null ? candidates.isEmpty() ? "unresolved" : "ambiguous" : "proposed",
						candidates.stream().map(a -> a.supplier() + ":" + a.articleId()).toList(),
						proposal == null ? null : proposal.supplier(), proposal == null ? null : proposal.articleId(),
						proposal == null ? null : proposal.gtin(), null, null, rule.id(), rule.version(),
						List.of(rule.bendGlobalId(), side), proposal == null || proposal.packSize() == null ? null
								: proposal.packSize().toPlainString(), "needs-review"));
			}
		}
		if ("work-package".equals(catalogue.packRoundingScope()))
			lines = packageOrders(lines, diagnostics, revisionKey);
		lines.sort(Comparator.comparing(Line::id));
		diagnostics.sort(String::compareTo);
		return new ManufacturingBom("1.0", engineering.sourceRevision(), catalogue.version(),
				List.copyOf(lines), List.copyOf(diagnostics));
	}

	private static List<Line> packageOrders(List<Line> source, List<String> diagnostics, String revisionKey) {
		Map<PackageKey, List<Line>> groups = new java.util.TreeMap<>(
				Comparator.comparing(PackageKey::workPackage).thenComparing(PackageKey::supplier)
						.thenComparing(PackageKey::articleId).thenComparing(PackageKey::unit));
		List<Line> output = new ArrayList<>();
		for (Line line : source) {
			if (line.articleId() == null || line.requiredQuantity() == null || line.designCode() == null) {
				output.add(line); continue;
			}
			if (line.workPackage() == null) {
				diagnostics.add("UNALLOCATED_ORDERING_SCOPE:" + line.id());
				output.add(withOrderQuantity(line, null));
				continue;
			}
			PackageKey key = new PackageKey(line.workPackage(), line.supplier(), line.articleId(), line.unit());
			groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(line);
		}
		for (var group : groups.entrySet()) {
			List<Line> members = group.getValue();
			Line first = members.getFirst();
			BigDecimal engineering = members.stream().map(line -> new BigDecimal(line.engineeringQuantity()))
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			BigDecimal required = members.stream().map(line -> new BigDecimal(line.requiredQuantity()))
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			String id = "urn:ifctolbd:mbom:" + revisionKey + ":package:"
					+ java.util.UUID.nameUUIDFromBytes((group.getKey().workPackage().length() + ":"
							+ group.getKey().workPackage() + group.getKey().supplier().length() + ":"
							+ group.getKey().supplier() + group.getKey().articleId().length() + ":"
							+ group.getKey().articleId() + group.getKey().unit().length() + ":"
							+ group.getKey().unit()).getBytes(StandardCharsets.UTF_8));
			String decisionIds = members.stream().map(Line::approvalDecisionId).filter(java.util.Objects::nonNull)
					.distinct().sorted().reduce((a, b) -> a + ";" + b).orElse(null);
			String reviewers = members.stream().map(Line::reviewer).filter(java.util.Objects::nonNull)
					.distinct().sorted().reduce((a, b) -> a + ";" + b).orElse(null);
			BigDecimal pack = first.packFactor() == null ? null : new BigDecimal(first.packFactor());
			output.add(new Line(id, members.stream().flatMap(line -> line.requirementIds().stream()).distinct().sorted().toList(),
					first.workPackage(), first.designCode(), engineering.stripTrailingZeros().toPlainString(),
					required.stripTrailingZeros().toPlainString(), round(required.toPlainString(), pack), first.unit(),
					members.stream().allMatch(line -> "approved".equals(line.state())) ? "approved" : "proposed",
					first.candidateArticleIds(), first.supplier(), first.articleId(), first.gtin(), decisionIds,
					reviewers, null, null, members.stream().flatMap(line -> line.sourceGlobalIds().stream())
							.distinct().sorted().toList(), first.packFactor(), "needs-review"));
		}
		return output;
	}
	private static Line withOrderQuantity(Line line, String quantity) {
		return new Line(line.id(), line.requirementIds(), line.workPackage(), line.designCode(),
				line.engineeringQuantity(), line.requiredQuantity(), quantity, line.unit(), line.state(),
				line.candidateArticleIds(), line.supplier(), line.articleId(), line.gtin(), line.approvalDecisionId(),
				line.reviewer(), line.ruleId(), line.ruleVersion(), line.sourceGlobalIds(), line.packFactor(),
				line.reviewStatus());
	}

	private static boolean compatible(Map<String, EngineeringBom.Evidence> required, Article article,
			Map<String, BigDecimal> tolerances) {
		for (var field : required.entrySet()) {
			if ("hostGlobalId".equals(field.getKey())) continue;
			String candidate = article.technical().get(field.getKey());
			if (candidate == null) return false;
			String requiredValue = field.getValue().normalizedValue() == null
					? field.getValue().rawValue() : field.getValue().normalizedValue();
			String requiredUnit = field.getValue().normalizedUnit();
			String offeredUnit = article.technicalUnits().get(field.getKey());
			if (requiredUnit != null && offeredUnit == null) return false;
			try {
				BigDecimal actual = new BigDecimal(candidate);
				if (offeredUnit != null && !offeredUnit.equals(requiredUnit)) {
					if (!"m".equals(requiredUnit)) return false;
					BigDecimal factor = switch (offeredUnit) {
						case "mm" -> new BigDecimal("0.001"); case "cm" -> new BigDecimal("0.01");
						default -> null;
					};
					if (factor == null) return false;
					actual = actual.multiply(factor);
				}
				BigDecimal tolerance = tolerances.getOrDefault(field.getKey(), BigDecimal.ZERO);
				if (actual.subtract(new BigDecimal(requiredValue)).abs().compareTo(tolerance) > 0) return false;
			} catch (NumberFormatException error) {
				if (offeredUnit != null || !candidate.equals(requiredValue)) return false;
			}
		}
		return true;
	}
	private static String round(String amount, BigDecimal packSize) {
		if (packSize == null) return amount;
		if (packSize.signum() <= 0) throw new IllegalArgumentException("packSize must be positive");
		BigDecimal value = new BigDecimal(amount);
		return value.divide(packSize, 0, RoundingMode.CEILING).multiply(packSize).stripTrailingZeros().toPlainString();
	}
}
