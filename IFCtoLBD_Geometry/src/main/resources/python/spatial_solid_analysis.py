#!/usr/bin/env python3
"""IFC 0.8.5 solid predicates for scoped area analysis (JSON on stdout).

The iterator owns its current native BRep. Copy its compound before advancing.
This program never edits the source IFC file.
"""

import bisect
import json
import math
import multiprocessing
import sys


def _members(model):
    result = {}
    for relation in model.by_type("IfcRelAssignsToGroup"):
        group = relation.RelatingGroup
        if group and group.is_a("IfcZone"):
            result.setdefault(group.GlobalId, []).extend(relation.RelatedObjects or ())
    return result


def _zone_spaces(zone, memberships, seen, stack):
    guid = zone.GlobalId
    if guid in stack:
        return set(), ["Cyclic zone membership involving " + guid]
    if guid in seen:
        return set(), []
    seen.add(guid)
    stack.add(guid)
    spaces = set()
    diagnostics = []
    for member in memberships.get(guid, ()):
        if member.is_a("IfcSpace") or member.is_a("IfcSpatialZone"):
            spaces.add(member.GlobalId)
        elif member.is_a("IfcZone"):
            nested, problems = _zone_spaces(member, memberships, seen, stack)
            spaces.update(nested)
            diagnostics.extend(problems)
        else:
            diagnostics.append("Unsupported zone member " + member.is_a())
    stack.remove(guid)
    if not spaces:
        diagnostics.append("Zone has no member spaces")
    return spaces, diagnostics


def _volume(shape):
    try:
        value = shape.volume().to_double()
        return value if math.isfinite(value) else None
    except Exception:
        return None


def _box(shape, settings):
    try:
        vertices = shape.Triangulate(settings).verts
        if not vertices:
            return None
        return tuple(min(vertices[i::3]) for i in range(3)) + tuple(
            max(vertices[i::3]) for i in range(3))
    except Exception:
        return None


def _candidate(a, b, tolerance):
    return all(a[i] <= b[i + 3] + tolerance and b[i] <= a[i + 3] + tolerance
               for i in range(3))


def _sub(a, b):
    return tuple(a[i] - b[i] for i in range(3))


def _add(a, b):
    return tuple(a[i] + b[i] for i in range(3))


def _mul(a, scalar):
    return tuple(value * scalar for value in a)


def _dot(a, b):
    return sum(a[i] * b[i] for i in range(3))


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def _norm(a):
    return math.sqrt(_dot(a, a))


def _clamp(value):
    return max(0.0, min(1.0, value))


def _point_triangle(point, triangle):
    a, b, c = triangle
    ab, ac, ap = _sub(b, a), _sub(c, a), _sub(point, a)
    d1, d2 = _dot(ab, ap), _dot(ac, ap)
    if d1 <= 0 and d2 <= 0:
        return _norm(ap)
    bp = _sub(point, b)
    d3, d4 = _dot(ab, bp), _dot(ac, bp)
    if d3 >= 0 and d4 <= d3:
        return _norm(bp)
    vc = d1 * d4 - d3 * d2
    if vc <= 0 and d1 >= 0 and d3 <= 0:
        return _norm(_sub(point, _add(a, _mul(ab, d1 / (d1 - d3)))))
    cp = _sub(point, c)
    d5, d6 = _dot(ab, cp), _dot(ac, cp)
    if d6 >= 0 and d5 <= d6:
        return _norm(cp)
    vb = d5 * d2 - d1 * d6
    if vb <= 0 and d2 >= 0 and d6 <= 0:
        return _norm(_sub(point, _add(a, _mul(ac, d2 / (d2 - d6)))))
    va = d3 * d6 - d5 * d4
    if va <= 0 and d4 - d3 >= 0 and d5 - d6 >= 0:
        factor = (d4 - d3) / ((d4 - d3) + (d5 - d6))
        return _norm(_sub(point, _add(b, _mul(_sub(c, b), factor))))
    normal = _cross(ab, ac)
    return abs(_dot(ap, normal)) / _norm(normal)


def _segment_segment(p1, q1, p2, q2):
    d1, d2, r = _sub(q1, p1), _sub(q2, p2), _sub(p1, p2)
    a, e, f = _dot(d1, d1), _dot(d2, d2), _dot(d2, r)
    if a < 1e-24 and e < 1e-24:
        return _norm(r)
    if a < 1e-24:
        s, t = 0.0, _clamp(f / e)
    else:
        c = _dot(d1, r)
        if e < 1e-24:
            t, s = 0.0, _clamp(-c / a)
        else:
            b = _dot(d1, d2)
            denominator = a * e - b * b
            s = 0.0 if denominator == 0 else _clamp((b * f - c * e) / denominator)
            t = (b * s + f) / e
            if t < 0:
                t, s = 0.0, _clamp(-c / a)
            elif t > 1:
                t, s = 1.0, _clamp((b - c) / a)
    return _norm(_sub(_add(p1, _mul(d1, s)), _add(p2, _mul(d2, t))))


def _segment_triangle(p, q, triangle):
    a, b, c = triangle
    direction = _sub(q, p)
    edge1, edge2 = _sub(b, a), _sub(c, a)
    h = _cross(direction, edge2)
    determinant = _dot(edge1, h)
    if abs(determinant) < 1e-14:
        return False
    inverse = 1.0 / determinant
    s = _sub(p, a)
    u = inverse * _dot(s, h)
    if u < -1e-12 or u > 1 + 1e-12:
        return False
    qvec = _cross(s, edge1)
    v = inverse * _dot(direction, qvec)
    if v < -1e-12 or u + v > 1 + 1e-12:
        return False
    distance = inverse * _dot(edge2, qvec)
    return -1e-12 <= distance <= 1 + 1e-12


def _triangles(shape, settings, origin):
    mesh = shape.Triangulate(settings)
    coordinates = mesh.verts
    vertices = [tuple(coordinates[i + j] - origin[j] for j in range(3))
                for i in range(0, len(coordinates), 3)]
    faces = mesh.faces
    return [(vertices[faces[i]], vertices[faces[i + 1]], vertices[faces[i + 2]])
            for i in range(0, len(faces), 3)]


def _surface_distance(first, second, settings, origin, limit):
    left = _triangles(first, settings, origin)
    right = _triangles(second, settings, origin)
    if not left or not right:
        return None
    minimum = math.inf
    for a in left:
        for b in right:
            for triangle, other in ((a, b), (b, a)):
                for point in triangle:
                    minimum = min(minimum, _point_triangle(point, other))
                for i in range(3):
                    if _segment_triangle(triangle[i], triangle[(i + 1) % 3], other):
                        return 0.0
            for i in range(3):
                for j in range(3):
                    minimum = min(minimum, _segment_segment(
                        a[i], a[(i + 1) % 3], b[j], b[(j + 1) % 3]))
    return minimum


def _physical(element):
    return element.is_a("IfcElement") and not (
        element.is_a("IfcFeatureElement") or element.is_a("IfcVirtualElement")
        or element.is_a("IfcElementAssembly") and element.Representation is None)


def analyze(filename, contact_tolerance_mm):
    import ifcopenshell
    import ifcopenshell.geom
    import ifcopenshell.ifcopenshell_wrapper as wrapper

    if not math.isfinite(contact_tolerance_mm) or contact_tolerance_mm < 0:
        raise ValueError("contact tolerance must be finite and nonnegative")
    tolerance = contact_tolerance_mm / 1000.0
    model = ifcopenshell.open(filename)
    spaces = list(model.by_type("IfcSpace"))
    try:
        spaces += list(model.by_type("IfcSpatialZone"))
    except RuntimeError:  # IFC2X3 has no IfcSpatialZone
        pass
    zones = list(model.by_type("IfcZone"))
    elements = [element for element in model.by_type("IfcElement") if _physical(element)]
    requested = spaces + elements
    settings = ifcopenshell.geom.settings()
    settings.set("use-world-coords", True)
    settings.set("iterator-output", wrapper.NATIVE)
    solids = {}
    problems = {}
    if requested:
        iterator = ifcopenshell.geom.iterator(settings, model, multiprocessing.cpu_count(), include=requested)
        if iterator.initialize():
            while True:
                native = iterator.get_native()
                guid = native.guid
                try:
                    geometry = native.geometry
                    if geometry is not None:
                        # Copy now. A retained BRepElement may lose its geometry after next().
                        solid = geometry.as_compound(True)
                        volume = _volume(solid)
                        if volume is None or volume <= 0 or not solid.is_manifold():
                            problems[guid] = "Open, degenerate, or invalid solid"
                        else:
                            solids[guid] = (solid, volume, _box(solid, settings))
                except Exception as exc:
                    problems[guid] = "Unsupported solid: " + str(exc)
                if not iterator.next():
                    break

    # The 0.8.5 triangle tree reports surface collision and clearance. It is
    # separate from the native BRep iterator because each has its own output.
    contacts = set()
    clearances = {}
    surface_error = None
    if spaces and elements:
        try:
            triangle_settings = ifcopenshell.geom.settings()
            triangle_settings.set("use-world-coords", True)
            triangle_iterator = ifcopenshell.geom.iterator(
                triangle_settings, model, multiprocessing.cpu_count(), include=requested)
            if triangle_iterator.initialize():
                tree = ifcopenshell.geom.tree()
                while True:
                    tree.add_element(triangle_iterator.get())
                    if not triangle_iterator.next():
                        break
                for clash in tree.clash_collision_many(spaces, elements, allow_touching=True):
                    contacts.add((clash.a.get_argument(0), clash.b.get_argument(0)))
                for clash in tree.clash_clearance_many(
                        spaces, elements, clearance=tolerance, check_all=True):
                    pair = (clash.a.get_argument(0), clash.b.get_argument(0))
                    clearances[pair] = min(clearances.get(pair, math.inf), clash.distance)
        except Exception as exc:
            surface_error = str(exc)

    memberships = _members(model)
    areas = []
    for area in spaces + zones:
        guid = area.GlobalId
        diagnostics = []
        members = []
        if area.is_a("IfcZone"):
            member_ids, diagnostics = _zone_spaces(area, memberships, set(), set())
            members = sorted(member_ids)
            for member_id in members:
                if member_id not in solids:
                    diagnostics.append("Missing usable member body: " + member_id +
                                       (" (" + problems[member_id] + ")" if member_id in problems else ""))
            if not diagnostics:
                try:
                    union = solids[members[0]][0]
                    for member_id in members[1:]:
                        union = union.add(solids[member_id][0])
                    volume = _volume(union)
                    if volume is None or volume <= 0 or not union.is_manifold():
                        diagnostics.append("Invalid member-space union")
                    else:
                        solids[guid] = (union, volume, _box(union, settings))
                except Exception as exc:
                    diagnostics.append("Unsupported member-space union: " + str(exc))
        elif guid not in solids:
            diagnostics.append(problems.get(guid, "Missing area body"))
        diagnostics = list(dict.fromkeys(diagnostics))
        areas.append({"id": guid, "kind": area.is_a(), "name": area.Name or "",
                      "members": members, "diagnostics": diagnostics, "matches": []})

    # Sweep the sorted X bounds before the full tolerance-expanded 3D box test.
    # Missing bodies remain in every area's preview as Unassessed.
    bounded_elements = sorted(((solids[element.GlobalId][2][0], element)
                               for element in elements if element.GlobalId in solids
                               and solids[element.GlobalId][2] is not None), key=lambda entry: entry[0])
    x_starts = [entry[0] for entry in bounded_elements]
    unbounded_elements = [element for element in elements
                          if element.GlobalId not in solids or solids[element.GlobalId][2] is None]
    for area in areas:
        area_data = solids.get(area["id"]) if not area["diagnostics"] else None
        if area_data is None:
            continue
        area_solid, _, area_box = area_data
        end = bisect.bisect_right(x_starts, area_box[3] + tolerance) if area_box else 0
        candidates = unbounded_elements + [element for _, element in bounded_elements[:end]
                                            if solids[element.GlobalId][2][3] >= area_box[0] - tolerance]
        for element in candidates:
            guid = element.GlobalId
            item = {"element": guid, "kind": element.is_a()}
            element_data = solids.get(guid)
            if element_data is None or area_box is None or element_data[2] is None:
                item.update(status="UNASSESSED", reason=problems.get(guid, "Missing element body or bounds"))
            elif not _candidate(area_box, element_data[2], tolerance):
                continue
            else:
                solid, total, _ = element_data
                try:
                    inside = _volume(solid.intersect(area_solid))
                    # Some OCCT 0.8.5 builds return the original small solid
                    # for small-solid-minus-containing-solid. Compute the
                    # outside difference from the union instead, and check
                    # it against the independently computed intersection.
                    outside = _volume(area_solid.add(solid).subtract(area_solid))
                    # This is a numerical volume bound, separate from contact length.
                    uncertainty = max(1e-9, total * 1e-8)
                    if inside is None or outside is None or inside < -uncertainty or outside < -uncertainty:
                        item.update(status="UNASSESSED", reason="Solid Boolean returned an invalid volume")
                    elif abs(inside + outside - total) > 10 * uncertainty:
                        item.update(status="UNASSESSED", reason="Solid Boolean volumes do not reconcile")
                    elif inside > uncertainty and outside <= uncertainty:
                        item.update(status="INSIDE")
                    elif inside > uncertainty and outside > uncertainty:
                        item.update(status="CROSSING", overlapFraction=inside / total)
                    elif inside <= uncertainty and outside > uncertainty:
                        pair = (area["id"], guid)
                        if area["kind"] == "IfcZone":
                            distance = _surface_distance(area_solid, solid, settings,
                                                         area_box[:3], tolerance)
                            if distance is None:
                                item.update(status="UNASSESSED", reason="Zone exterior surface is unavailable")
                            elif distance <= tolerance:
                                item.update(status="TOUCHING", distanceMetres=distance,
                                            proximity=distance > 1e-9)
                            else:
                                continue
                        elif pair in contacts:
                            item.update(status="TOUCHING", distanceMetres=0.0, proximity=False)
                        elif pair in clearances:
                            item.update(status="TOUCHING", distanceMetres=clearances[pair], proximity=True)
                        elif surface_error is None:
                            continue
                        else:
                            item.update(status="UNASSESSED", reason="Surface predicate failed: " + surface_error)
                    else:
                        item.update(status="UNASSESSED", reason="Overlap is within the solid volume bound")
                except Exception as exc:
                    item.update(status="UNASSESSED", reason="Solid predicate failed: " + str(exc))
            area["matches"].append(item)
    return {"contactToleranceMm": contact_tolerance_mm, "areas": areas}


def main():
    if len(sys.argv) != 3:
        print("Usage: spatial_solid_analysis.py model.ifc contact-tolerance-mm", file=sys.stderr)
        return 2
    try:
        print(json.dumps(analyze(sys.argv[1], float(sys.argv[2]))))
        return 0
    except Exception as exc:
        print("Spatial analysis failed: " + str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
