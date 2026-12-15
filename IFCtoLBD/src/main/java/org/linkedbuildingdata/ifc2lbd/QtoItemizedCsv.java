package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/** Itemized CSV for a declared storey subtotal, with spreadsheet-safe text cells. */
public final class QtoItemizedCsv {
	private QtoItemizedCsv() { }

	public static String render(QtoStoreyMaterialVolume.Report report) {
		Objects.requireNonNull(report, "report");
		StringBuilder csv = new StringBuilder();
		csv.append("row_type,storey,material,revision,element,observation,cubic_metres,status,scoped_elements,assigned_elements\r\n");
		row(csv, "summary", report.storeyIri(), report.materialIri(), report.revisionIri(), "", "",
				report.declaredSubtotalCubicMetres() == null ? ""
						: report.declaredSubtotalCubicMetres().toPlainString(), "declared_subtotal",
				Integer.toString(report.scopedElements()), Integer.toString(report.assignedElements()));
		for (var contributor : report.contributors())
			row(csv, "contributor", report.storeyIri(), report.materialIri(), report.revisionIri(),
					contributor.elementIri(), contributor.observationIri(),
					contributor.cubicMetres().toPlainString(), "included", "", "");
		for (var exclusion : report.exclusions())
			row(csv, "exclusion", report.storeyIri(), report.materialIri(), report.revisionIri(),
					exclusion.elementIri(), "", "", exclusion.code(), "", "");
		return csv.toString();
	}

	/** Creates a new file and removes an incomplete file on write failure. */
	public static void writeNew(QtoStoreyMaterialVolume.Report report, Path outputPath) throws IOException {
		String content = render(report);
		Path output = Objects.requireNonNull(outputPath, "outputPath").toAbsolutePath().normalize();
		if (!Files.isDirectory(output.getParent()))
			throw new IllegalArgumentException("Output directory does not exist: " + output.getParent());
		var stream = Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
		try (stream) { stream.write(content.getBytes(StandardCharsets.UTF_8)); }
		catch (IOException | RuntimeException failure) {
			Files.deleteIfExists(output);
			throw failure;
		}
	}

	private static void row(StringBuilder csv, String... values) {
		for (int index = 0; index < values.length; index++) {
			if (index > 0) csv.append(',');
			String value = Objects.requireNonNull(values[index], "CSV field");
			if (index == 1 || index == 2 || index == 3 || index == 4 || index == 5 || index == 7)
				value = safeText(value);
			csv.append('"').append(value.replace("\"", "\"\"")).append('"');
		}
		csv.append("\r\n");
	}

	private static String safeText(String value) {
		if (value.isEmpty()) return value;
		int first = value.codePointAt(0);
		if (Character.isWhitespace(first) || first == '=' || first == '+' || first == '-'
				|| first == '@' || Character.isISOControl(first)) return "'" + value;
		return value;
	}
}
