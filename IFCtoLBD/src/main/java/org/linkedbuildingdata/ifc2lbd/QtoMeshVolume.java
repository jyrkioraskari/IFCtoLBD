package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import de.rwth_aachen.dc.lbd.TessellatedMesh;

/** Conservative net solid volume from an already opened triangle mesh. */
public final class QtoMeshVolume {
	public record Result(String code, BigDecimal cubicMetres, int triangles) {
		public boolean measured() { return "MEASURED".equals(code); }
	}

	private record Edge(int low, int high) { }
	private static final class EdgeUse {
		int count;
		int direction;
	}

	private QtoMeshVolume() { }

	/**
	 * Requires an affine transform, finite positive unit factor and manifold mesh
	 * whose adjacent triangles use opposite directions along every shared edge.
	 * Vertex indices must be shared at seams; the method does not weld or repair.
	 */
	public static Result measure(TessellatedMesh mesh, GeometryResult.Metadata metadata) {
		if (mesh == null) return new Result("MISSING_GEOMETRY", null, 0);
		int[] indices = mesh.indices();
		if (indices.length == 0) return new Result("EMPTY_MESH", null, 0);
		if (metadata == null || !Double.isFinite(metadata.unitToMetres()) || metadata.unitToMetres() <= 0)
			return new Result("UNRESOLVED_GEOMETRY_UNIT", null, indices.length / 3);
		double[] transform = mesh.localToWorld();
		if (!affine(transform)) return new Result("INVALID_TRANSFORM", null, indices.length / 3);
		double[] positions = mesh.positions();
		double[] world = new double[positions.length];
		for (int i = 0; i < positions.length; i += 3) {
			double x = positions[i], y = positions[i + 1], z = positions[i + 2];
			world[i] = (transform[0] * x + transform[4] * y + transform[8] * z + transform[12]) * metadata.unitToMetres();
			world[i + 1] = (transform[1] * x + transform[5] * y + transform[9] * z + transform[13]) * metadata.unitToMetres();
			world[i + 2] = (transform[2] * x + transform[6] * y + transform[10] * z + transform[14]) * metadata.unitToMetres();
			if (!Double.isFinite(world[i]) || !Double.isFinite(world[i + 1]) || !Double.isFinite(world[i + 2]))
				return new Result("INVALID_COORDINATE", null, indices.length / 3);
		}
		Map<Edge, EdgeUse> edges = new HashMap<>();
		double volumeSix = 0;
		int anchor = indices[0] * 3;
		double ox = world[anchor], oy = world[anchor + 1], oz = world[anchor + 2];
		for (int i = 0; i < indices.length; i += 3) {
			int a = indices[i], b = indices[i + 1], c = indices[i + 2];
			if (a == b || b == c || c == a)
				return new Result("DEGENERATE_TRIANGLE", null, indices.length / 3);
			double ax = world[3 * a] - ox, ay = world[3 * a + 1] - oy, az = world[3 * a + 2] - oz;
			double bx = world[3 * b] - ox, by = world[3 * b + 1] - oy, bz = world[3 * b + 2] - oz;
			double cx = world[3 * c] - ox, cy = world[3 * c + 1] - oy, cz = world[3 * c + 2] - oz;
			double crossX = (by - ay) * (cz - az) - (bz - az) * (cy - ay);
			double crossY = (bz - az) * (cx - ax) - (bx - ax) * (cz - az);
			double crossZ = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
			double area2 = Math.hypot(Math.hypot(crossX, crossY), crossZ);
			if (!Double.isFinite(area2) || area2 <= 1e-12)
				return new Result("DEGENERATE_TRIANGLE", null, indices.length / 3);
			volumeSix += ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz)
					+ az * (bx * cy - by * cx);
			use(edges, a, b);
			use(edges, b, c);
			use(edges, c, a);
		}
		for (EdgeUse edge : edges.values()) {
			if (edge.count != 2) return new Result("OPEN_OR_NONMANIFOLD_MESH", null, indices.length / 3);
			if (edge.direction != 0) return new Result("INCONSISTENT_ORIENTATION", null, indices.length / 3);
		}
		double cubicMetres = Math.abs(volumeSix) / 6d;
		if (!Double.isFinite(cubicMetres) || cubicMetres <= 1e-12)
			return new Result("ZERO_OR_INVALID_VOLUME", null, indices.length / 3);
		return new Result("MEASURED", BigDecimal.valueOf(cubicMetres), indices.length / 3);
	}

	private static void use(Map<Edge, EdgeUse> edges, int from, int to) {
		Edge key = new Edge(Math.min(from, to), Math.max(from, to));
		EdgeUse edge = edges.computeIfAbsent(key, ignored -> new EdgeUse());
		edge.count++;
		edge.direction += from < to ? 1 : -1;
	}

	private static boolean affine(double[] matrix) {
		for (double value : matrix) if (!Double.isFinite(value)) return false;
		if (Math.abs(matrix[3]) > 1e-12 || Math.abs(matrix[7]) > 1e-12
				|| Math.abs(matrix[11]) > 1e-12 || Math.abs(matrix[15] - 1) > 1e-12) return false;
		double determinant = matrix[0] * (matrix[5] * matrix[10] - matrix[9] * matrix[6])
				- matrix[4] * (matrix[1] * matrix[10] - matrix[9] * matrix[2])
				+ matrix[8] * (matrix[1] * matrix[6] - matrix[5] * matrix[2]);
		return Double.isFinite(determinant) && Math.abs(determinant) > 1e-15;
	}
}
