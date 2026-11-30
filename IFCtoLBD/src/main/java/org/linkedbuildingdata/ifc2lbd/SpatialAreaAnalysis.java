package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.apache.jena.rdf.model.Resource;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;

/** IFC space and zone solid results, independent of JavaFX. */
public final class SpatialAreaAnalysis {
    private static final String SCRIPT = "/python/spatial_solid_analysis.py";
    private static final Duration TIMEOUT = Duration.ofMinutes(10);

    public record Match(String element, String kind, String status, String reason,
            Double overlapFraction, Double distanceMetres, Boolean proximity) { }
    public record Area(String id, String kind, String name, List<String> members,
            List<String> diagnostics, List<Match> matches) { }
    public record Result(double contactToleranceMm, List<Area> areas) { }

    private SpatialAreaAnalysis() { }

    /** Applies the conversion's mapped element/type selection to preview and export. */
    public static Result withMappedElements(Result analysis, Map<String, List<Resource>> mapped) {
        Objects.requireNonNull(analysis, "analysis");
        Objects.requireNonNull(mapped, "mapped");
        return new Result(analysis.contactToleranceMm(), analysis.areas().stream()
                .map(area -> new Area(area.id(), area.kind(), area.name(), area.members(), area.diagnostics(),
                        area.matches().stream().filter(match -> mapped.containsKey(match.element())).toList()))
                .toList());
    }

    /** Runs one native IfcOpenShell analysis. The result can be reused for export choices. */
    public static Result analyze(Path ifcFile, double contactToleranceMm) throws IOException, InterruptedException {
        Objects.requireNonNull(ifcFile, "ifcFile");
        if (!Files.isRegularFile(ifcFile)) throw new IllegalArgumentException("Cannot read IFC file: " + ifcFile);
        if (!Double.isFinite(contactToleranceMm) || contactToleranceMm < 0)
            throw new IllegalArgumentException("Contact tolerance must be finite and nonnegative");
        Path script = Files.createTempFile("ifctolbd-spatial-", ".py");
        Path output = Files.createTempFile("ifctolbd-spatial-", ".json");
        Path error = Files.createTempFile("ifctolbd-spatial-", ".err");
        try {
            try (InputStream source = SpatialAreaAnalysis.class.getResourceAsStream(SCRIPT)) {
                if (source == null) throw new IOException("Spatial solid backend is missing from the distribution");
                Files.copy(source, script, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            String python = pythonExecutable(System.getProperty("os.name", ""),
                    System.getProperty("ifctolbd.ifcopenshell.python"));
            Process process = new ProcessBuilder(python, script.toString(), ifcFile.toAbsolutePath().toString(),
                    Double.toString(contactToleranceMm))
                    .redirectOutput(output.toFile()).redirectError(error.toFile()).start();
            try {
                if (!process.waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    throw new IOException("Spatial analysis timed out after " + TIMEOUT.toMinutes() + " minutes");
                }
            } catch (InterruptedException interrupted) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw interrupted;
            }
            if (process.exitValue() != 0)
                throw new IOException("Spatial analysis failed: " + Files.readString(error).strip());
            Result result = new ObjectMapper().readValue(output.toFile(), Result.class);
            if (result.areas() == null) throw new IOException("Spatial backend returned no area list");
            return result;
        } finally {
            Files.deleteIfExists(script);
            Files.deleteIfExists(output);
            Files.deleteIfExists(error);
        }
    }

    static String pythonExecutable(String osName, String configuredPython) {
        if (configuredPython != null) return configuredPython;
        return osName.toLowerCase(java.util.Locale.ROOT).contains("win") ? "python" : "python3";
    }
}
