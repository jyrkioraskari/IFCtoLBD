"""Fixture-specific source check, independent of IFCtoLBD's RDF mapping."""

import json
import re
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[2] / "IFCtoLBD/src/test/resources/Duplex_A.ifc"
text = SOURCE.read_text(encoding="utf-8")
entities = {
    match.group(1): (match.group(2).upper(), match.group(3))
    for match in re.finditer(r"#(\d+)\s*=\s*(IFC\w+)\((.*?)\);", text, re.S)
}

storey = "133"
contained = set()
for kind, body in entities.values():
    if kind == "IFCRELCONTAINEDINSPATIALSTRUCTURE" and re.search(rf"\)\s*,\s*#{storey}\s*$", body):
        object_list = re.search(r"\(([#0-9,\s]+)\)\s*,\s*#133\s*$", body)
        assert object_list, "Expected explicit Level 1 object list"
        contained.update(re.findall(r"#(\d+)", object_list.group(1)))
doors = {identifier for identifier in contained if entities.get(identifier, (None,))[0] == "IFCDOOR"}
assert len(doors) == 6, f"Expected six Level 1 doors, found {len(doors)}"

rated = set()
for identifier in doors:
    for kind, body in entities.values():
        if kind != "IFCRELDEFINESBYPROPERTIES":
            continue
        association = re.search(r"\(([#0-9,\s]+)\)\s*,\s*#(\d+)\s*$", body)
        if not association or identifier not in re.findall(r"#(\d+)", association.group(1)):
            continue
        pset = entities.get(association.group(2))
        if not pset or pset[0] != "IFCPROPERTYSET" or "'Pset_DoorCommon'" not in pset[1]:
            continue
        for property_id in re.findall(r"#(\d+)", pset[1]):
            property_entity = entities.get(property_id)
            if property_entity and property_entity[0] == "IFCPROPERTYSINGLEVALUE" and re.search(
                r"^'FireRating'\s*,", property_entity[1]
            ):
                assert "IFCLABEL('Fire Rating')" in property_entity[1]
                rated.add(identifier)
assert rated == doors, f"FireRating property missing from {doors - rated}"

connector = "16009"
assert entities[connector][0] == "IFCDOOR"
assert entities[connector][1].startswith("'1hOSvn6df7F8_7GcBWlS8Z'")
for room in ("196", "1503"):
    assert any(
        kind.startswith("IFCRELSPACEBOUNDARY")
        and re.search(rf",\s*#{room}\s*,\s*#{connector}\s*,", body)
        for kind, body in entities.values()
    ), f"Door {connector} has no declared boundary to room {room}"

print(json.dumps({"doorCount": len(doors), "ratedDoors": len(rated),
                  "routeConnectorGuid": "1hOSvn6df7F8_7GcBWlS8Z"}))
