package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import de.rwth_aachen.dc.lbd.TessellatedMesh;

class QtoMeshVolumeTest {
	private static final double[] VERTICES = {
		0, 0, 0, 1000, 0, 0, 1000, 2000, 0, 0, 2000, 0,
		0, 0, 3000, 1000, 0, 3000, 1000, 2000, 3000, 0, 2000, 3000
	};
	private static final int[] FACES = {
		0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7,
		0, 1, 5, 0, 5, 4, 3, 7, 6, 3, 6, 2,
		0, 4, 7, 0, 7, 3, 1, 2, 6, 1, 6, 5
	};
	private static final GeometryResult.Metadata MILLIMETRES = new GeometryResult.Metadata(
			GeometryResult.CoordinateSpace.LOCAL_ENGINEERING, null, "millimetre", 0.001,
			true, false, List.of());

	@Test
	void measuresClosedBoxWithUnitScale() {
		var result = QtoMeshVolume.measure(mesh(FACES), MILLIMETRES);
		assertEquals("MEASURED", result.code());
		assertEquals(0, result.cubicMetres().compareTo(new BigDecimal("6")));
		assertEquals(12, result.triangles());
	}

	@Test
	void rejectsOpenAndInconsistentlyOrientedMeshes() {
		var open = QtoMeshVolume.measure(mesh(Arrays.copyOf(FACES, FACES.length - 3)), MILLIMETRES);
		assertEquals("OPEN_OR_NONMANIFOLD_MESH", open.code());
		assertNull(open.cubicMetres());
		int[] reversed = FACES.clone();
		int swap = reversed[1]; reversed[1] = reversed[2]; reversed[2] = swap;
		assertEquals("INCONSISTENT_ORIENTATION", QtoMeshVolume.measure(mesh(reversed), MILLIMETRES).code());
	}

	@Test
	void requiresKnownUnitsAndGeometry() {
		assertEquals("MISSING_GEOMETRY", QtoMeshVolume.measure(null, MILLIMETRES).code());
		assertEquals("UNRESOLVED_GEOMETRY_UNIT", QtoMeshVolume.measure(mesh(FACES),
				GeometryResult.Metadata.unknownLocal()).code());
		assertTrue(!QtoMeshVolume.measure(mesh(FACES), GeometryResult.Metadata.unknownLocal()).measured());
	}

	@Test
	void deductsOneThroughOpeningOnce() {
		var metres = GeometryResult.Metadata.ifcOpenShellWorldMetres();
		var gross = QtoMeshVolume.measure(wall(false), metres);
		var net = QtoMeshVolume.measure(wall(true), metres);
		assertEquals("MEASURED", gross.code());
		assertEquals("MEASURED", net.code());
		assertEquals(6.0, gross.cubicMetres().doubleValue(), 1e-12);
		assertEquals(5.6, net.cubicMetres().doubleValue(), 1e-12);
		assertEquals(0.4, gross.cubicMetres().subtract(net.cubicMetres()).doubleValue(), 1e-12);
	}

	private static TessellatedMesh wall(boolean opening) {
		double[] x = { 0, 4, 6, 10 };
		double[] z = { 0, 1, 2, 3 };
		Map<String, Integer> vertices = new LinkedHashMap<>();
		List<double[]> points = new ArrayList<>();
		List<Integer> faces = new ArrayList<>();
		for (int i = 0; i < 3; i++) for (int k = 0; k < 3; k++) {
			if (opening && i == 1 && k == 1) continue;
			double x0 = x[i], x1 = x[i + 1], z0 = z[k], z1 = z[k + 1];
			quad(vertices, points, faces, x0, 0, z0, x1, 0, z0, x1, 0, z1, x0, 0, z1);
			quad(vertices, points, faces, x0, .2, z0, x0, .2, z1, x1, .2, z1, x1, .2, z0);
			if (i == 0 || opening && i == 2 && k == 1)
				quad(vertices, points, faces, x0, 0, z0, x0, 0, z1, x0, .2, z1, x0, .2, z0);
			if (i == 2 || opening && i == 0 && k == 1)
				quad(vertices, points, faces, x1, 0, z0, x1, .2, z0, x1, .2, z1, x1, 0, z1);
			if (k == 0 || opening && k == 2 && i == 1)
				quad(vertices, points, faces, x0, 0, z0, x0, .2, z0, x1, .2, z0, x1, 0, z0);
			if (k == 2 || opening && k == 0 && i == 1)
				quad(vertices, points, faces, x0, 0, z1, x1, 0, z1, x1, .2, z1, x0, .2, z1);
		}
		double[] coordinates = new double[points.size() * 3];
		for (int i = 0; i < points.size(); i++) System.arraycopy(points.get(i), 0, coordinates, i * 3, 3);
		return new TessellatedMesh("wall", coordinates, null,
				faces.stream().mapToInt(Integer::intValue).toArray(), List.of(), null,
				TessellatedMesh.identityTransform());
	}

	private static void quad(Map<String, Integer> vertices, List<double[]> points,
			List<Integer> faces, double... values) {
		int[] ids = new int[4];
		for (int i = 0; i < 4; i++) {
			double[] xyz = Arrays.copyOfRange(values, i * 3, i * 3 + 3);
			String key = Arrays.toString(xyz);
			Integer existing = vertices.get(key);
			if (existing == null) {
				existing = points.size();
				vertices.put(key, existing);
				points.add(xyz);
			}
			ids[i] = existing;
		}
		for (int index : new int[] { ids[0], ids[1], ids[2], ids[0], ids[2], ids[3] }) faces.add(index);
	}

	private static TessellatedMesh mesh(int[] faces) {
		return new TessellatedMesh("test", VERTICES, null, faces, List.of(), null,
				TessellatedMesh.identityTransform());
	}
}
