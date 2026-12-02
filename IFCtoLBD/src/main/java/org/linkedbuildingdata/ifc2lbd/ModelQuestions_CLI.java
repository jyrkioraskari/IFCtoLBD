package org.linkedbuildingdata.ifc2lbd;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;

/** Local, non-AI entry point for the read-only loaded-model questions. */
public final class ModelQuestions_CLI {
	private ModelQuestions_CLI() { }

	public static void main(String[] args) {
		if (args.length < 3) throw new IllegalArgumentException(usage());
		String command = args[1];
		boolean geometryFallback = command.equals("route-geometry") || command.equals("connectivity-geometry");
		boolean connectivity = command.equals("route") || command.equals("connectivity") || geometryFallback;
		java.io.PrintStream output = System.out;
		String response;
		// Converter construction and progress belong on stderr; stdout stays machine-readable.
		System.setOut(System.err);
		try (McpConversionBridge bridge = new McpConversionBridge("https://example.com/ifctolbd/",
				true, 2, null, null)) {
			try (ConversionResult result = bridge.convert(args[0], "evidence", null, null,
					null, null, null, null, connectivity, geometryFallback)) {
				Model data = result.getModel();
				response = switch (command) {
				case "count" -> {
					if (args.length < 3 || args.length > 4) throw new IllegalArgumentException(usage());
					yield bridge.countElementsByStoreyJson(data, args[2], args.length == 4 ? args[3] : null);
				}
				case "property" -> {
					if (args.length < 6 || args.length > 8) throw new IllegalArgumentException(usage());
					yield bridge.filterElementsByPropertyJson(data, args[2], args[3], args[4], args[5],
							args.length > 6 ? Integer.parseInt(args[6]) : 0,
							args.length > 7 ? Integer.parseInt(args[7]) : 100);
				}
				case "quantities" -> {
					if (args.length < 3 || args.length > 5) throw new IllegalArgumentException(usage());
					yield bridge.getQuantitiesJson(data, args[2], args.length > 3 ? args[3] : null,
							args.length > 4 ? args[4] : null, 0, 100);
				}
				case "route", "route-geometry" -> {
					if (args.length != 4) throw new IllegalArgumentException(usage());
					yield bridge.routeRoomsJson(args[2], args[3]);
				}
				case "connectivity", "connectivity-geometry" -> {
					if (args.length != 3 || !args[2].equals("turtle")) throw new IllegalArgumentException(usage());
					java.io.ByteArrayOutputStream turtle = new java.io.ByteArrayOutputStream();
					RDFDataMgr.write(turtle, bridge.roomConnectivityModel(), RDFFormat.TURTLE_PRETTY);
					yield turtle.toString(java.nio.charset.StandardCharsets.UTF_8);
				}
				default -> throw new IllegalArgumentException(usage());
				};
			}
		} finally { System.setOut(output); }
		output.println(response);
	}

	private static String usage() {
		return "Usage: ModelQuestions_CLI IFC_FILE count STOREY [TYPE] | "
				+ "property STOREY TYPE PROPERTY_SET PROPERTY [OFFSET] [LIMIT] | "
				+ "quantities ELEMENT [QUANTITY_SET] [QUANTITY] | route FROM_ROOM TO_ROOM | "
				+ "route-geometry FROM_ROOM TO_ROOM | connectivity turtle | connectivity-geometry turtle";
	}
}
