package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;

/** Writes one complete scoped RDF graph per selected spatial area. */
public final class SpatialGraphExporter {
    public enum Format { TURTLE, TRIG }
    public static final Set<String> DEFAULT_MATCHES = Set.of("INSIDE", "TOUCHING", "CROSSING");
    private static final String EVIDENCE = "https://w3id.org/ifctolbd/evidence#";
    private static final String QUDT_METRE = "http://qudt.org/vocab/unit/M";

    public record Delivered(Path path, int graphCount, List<String> incompleteAreaIds) { }
    private record Selected(SpatialAreaAnalysis.Area area, Resource resource) { }

    private SpatialGraphExporter() { }

    public static Delivered export(ConversionResult conversion, Map<String, List<Resource>> byGuid,
            SpatialAreaAnalysis.Result analysis, List<String> selections, Set<String> matches,
            Format format, Path destination) throws IOException {
        Objects.requireNonNull(conversion, "conversion");
        Objects.requireNonNull(byGuid, "byGuid");
        Objects.requireNonNull(analysis, "analysis");
        Objects.requireNonNull(selections, "selections");
        Objects.requireNonNull(matches, "matches");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(destination, "destination");
        if (selections.isEmpty()) throw new IllegalArgumentException("Select at least one spatial area");
        if (!DEFAULT_MATCHES.containsAll(matches)) throw new IllegalArgumentException("Unknown spatial match filter: " + matches);
        Map<String, Selected> selected = new LinkedHashMap<>();
        for (String input : selections) {
            List<Selected> found = new ArrayList<>();
            for (SpatialAreaAnalysis.Area area : analysis.areas()) {
                for (Resource resource : byGuid.getOrDefault(area.id(), List.of())) {
                    if (input.equals(area.id()) || input.equals(resource.getURI())) found.add(new Selected(area, resource));
                }
            }
            if (found.isEmpty()) throw new IllegalArgumentException("Unknown or out-of-scope spatial area: " + input);
            if (found.size() != 1) throw new IllegalArgumentException("Ambiguous spatial area: " + input);
            selected.put(found.get(0).area().id(), found.get(0));
        }
        int count = selected.size();
        String extension = format == Format.TRIG ? ".trig" : count == 1 ? ".ttl" : ".zip";
        if (!destination.getFileName().toString().toLowerCase().endsWith(extension))
            throw new IllegalArgumentException("Spatial export with " + count + " area graphs requires " + extension);
        Path parent = destination.toAbsolutePath().getParent();
        if (parent == null || !Files.isDirectory(parent)) throw new IllegalArgumentException("Output directory does not exist: " + parent);
        Path temporary = Files.createTempFile(parent, ".ifctolbd-spatial-", extension + ".tmp");
        List<String> incomplete = new ArrayList<>();
        try {
            if (format == Format.TRIG) {
                Dataset dataset = DatasetFactory.createTxnMem();
                try {
                    for (Selected area : selected.values()) {
                        checkCancelled();
                        if (!area.area().diagnostics().isEmpty()) incomplete.add(area.area().id());
                        dataset.addNamedModel(graphIri(area.resource()), graph(conversion.getModel(), byGuid, area,
                                matches, analysis.contactToleranceMm()));
                    }
                    try (OutputStream stream = Files.newOutputStream(temporary)) {
                        RDFDataMgr.write(stream, dataset, RDFFormat.TRIG_PRETTY);
                    }
                } finally { dataset.close(); }
            } else if (count == 1) {
                Selected area = selected.values().iterator().next();
                if (!area.area().diagnostics().isEmpty()) incomplete.add(area.area().id());
                Model model = graph(conversion.getModel(), byGuid, area, matches, analysis.contactToleranceMm());
                try (OutputStream stream = Files.newOutputStream(temporary)) {
                    RDFDataMgr.write(stream, model, RDFFormat.TURTLE_PRETTY);
                } finally { model.close(); }
            } else {
                try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                    for (Selected area : selected.values()) {
                        checkCancelled();
                        if (!area.area().diagnostics().isEmpty()) incomplete.add(area.area().id());
                        zip.putNextEntry(new ZipEntry(entryName(area.area())));
                        Model model = graph(conversion.getModel(), byGuid, area, matches,
                                analysis.contactToleranceMm());
                        try {
                            RDFDataMgr.write(zip, model, RDFFormat.TURTLE_PRETTY);
                        } finally { model.close(); }
                        zip.closeEntry();
                    }
                }
            }
            checkCancelled();
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return new Delivered(destination, count, List.copyOf(incomplete));
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Model graph(Model source, Map<String, List<Resource>> byGuid, Selected selected,
            Set<String> matches, double contactToleranceMm) {
        Model output = ModelFactory.createDefaultModel();
        output.setNsPrefixes(source.getNsPrefixMap());
        output.setNsPrefix("evidence", EVIDENCE);
        Set<Resource> roots = new HashSet<>();
        roots.add(selected.resource());
        for (String member : selected.area().members()) roots.addAll(byGuid.getOrDefault(member, List.of()));
        List<SpatialAreaAnalysis.Match> included = new ArrayList<>();
        for (SpatialAreaAnalysis.Match match : selected.area().matches()) {
            if (!matches.contains(match.status())) continue;
            List<Resource> mapped = byGuid.getOrDefault(match.element(), List.of());
            if (mapped.size() != 1) continue;
            roots.add(mapped.get(0));
            included.add(match);
        }
        Set<Resource> mappedResources = new HashSet<>();
        byGuid.values().forEach(mappedResources::addAll);
        copyClosure(source, output, roots, mappedResources);
        addParentContext(source, output, selected.resource());
        for (String member : selected.area().members())
            for (Resource mapped : byGuid.getOrDefault(member, List.of())) addParentContext(source, output, mapped);
        Resource area = selected.resource();
        for (String member : selected.area().members())
            for (Resource mapped : byGuid.getOrDefault(member, List.of()))
                output.add(area, BOT.containsZone, mapped);
        for (SpatialAreaAnalysis.Match match : included) {
            Resource element = byGuid.get(match.element()).get(0);
            Resource decision = output.createResource("urn:ifctolbd:spatial-match:" + hash(
                    area.getURI() + "|" + element.getURI()))
                    .addProperty(RDF.type, output.createResource(EVIDENCE + "GeometricMembership"))
                    .addProperty(output.createProperty(EVIDENCE + "area"), area)
                    .addProperty(output.createProperty(EVIDENCE + "element"), element)
                    .addLiteral(output.createProperty(EVIDENCE + "classification"), match.status())
                    .addLiteral(output.createProperty(EVIDENCE + "derivationMethod"), "IfcOpenShell native BRep 0.8.5")
                    .addLiteral(output.createProperty(EVIDENCE + "contactToleranceMetres"),
                            contactToleranceMm / 1000.0);
            if (match.overlapFraction() != null)
                decision.addLiteral(output.createProperty(EVIDENCE + "overlapFraction"), match.overlapFraction());
            if (match.distanceMetres() != null)
                decision.addLiteral(output.createProperty(EVIDENCE + "distanceMetres"), match.distanceMetres())
                        .addProperty(output.createProperty(EVIDENCE + "distanceUnit"), output.createResource(QUDT_METRE));
            if (Boolean.TRUE.equals(match.proximity()))
                decision.addLiteral(output.createProperty(EVIDENCE + "proximityOnly"), true);
            output.add(area, output.createProperty(EVIDENCE + "hasGeometricMembership"), decision);
            switch (match.status()) {
                case "INSIDE" -> output.add(area, BOT.containsElement, element);
                case "CROSSING" -> output.add(area, output.createProperty(BOT.ns + "intersectingElement"), element);
                case "TOUCHING" -> {
                    if (!Boolean.TRUE.equals(match.proximity())) output.add(area, BOT.adjacentElement, element);
                }
                default -> { }
            }
        }
        return output;
    }

    private static void copyClosure(Model source, Model output, Set<Resource> roots, Set<Resource> mapped) {
        ArrayDeque<Resource> pending = new ArrayDeque<>(roots);
        Set<Resource> visited = new HashSet<>();
        while (!pending.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            Resource subject = pending.removeFirst();
            if (!visited.add(subject)) continue;
            for (Statement statement : source.listStatements(subject, null, (RDFNode) null).toList()) {
                String predicate = statement.getPredicate().getURI();
                if (predicate.startsWith(BOT.ns) && !predicate.equals(RDF.type.getURI())) {
                    if (statement.getPredicate().equals(BOT.hasSubElement) && statement.getObject().isResource()
                            && roots.contains(statement.getObject().asResource())) output.add(statement);
                    continue;
                }
                output.add(statement);
                RDFNode object = statement.getObject();
                if (object.isResource() && !statement.getPredicate().equals(RDF.type)) {
                    Resource next = object.asResource();
                    if (!mapped.contains(next) && source.contains(next, null, (RDFNode) null)) pending.add(next);
                }
            }
        }
    }

    private static void addParentContext(Model source, Model output, Resource area) {
        for (Statement storeyLink : source.listStatements(null, BOT.hasSpace, area).toList()) {
            Resource storey = storeyLink.getSubject();
            output.add(storeyLink);
            copyContextDescription(source, output, storey);
            for (Statement buildingLink : source.listStatements(null, BOT.hasStorey, storey).toList()) {
                output.add(buildingLink);
                copyContextDescription(source, output, buildingLink.getSubject());
            }
        }
    }

    private static void copyContextDescription(Model source, Model output, Resource context) {
        for (Statement statement : source.listStatements(context, null, (RDFNode) null).toList()) {
            String predicate = statement.getPredicate().getURI().toLowerCase();
            if (statement.getPredicate().equals(RDF.type) || statement.getObject().isLiteral()
                    && (predicate.endsWith("label") || predicate.contains("name") || predicate.contains("globalid")))
                output.add(statement);
        }
    }

    private static String graphIri(Resource area) { return area.getURI() + "/spatial-graph"; }
    private static String entryName(SpatialAreaAnalysis.Area area) {
        String safe = area.name().replaceAll("[^A-Za-z0-9_-]", "_").replaceAll("_+", "_");
        if (safe.isBlank()) safe = area.kind();
        if (safe.length() > 48) safe = safe.substring(0, 48);
        return safe + "_" + hash(area.id()).substring(0, 12) + ".ttl";
    }
    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Spatial export cancelled");
    }
}
