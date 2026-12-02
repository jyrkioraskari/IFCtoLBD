"use strict";

const assert = require("node:assert/strict");
let buffer = "";
process.stdin.setEncoding("utf8");
process.stdin.on("data", (part) => { buffer += part; });
process.stdin.on("end", () => {
  const responses = new Map(buffer.trim().split("\n").map((line) => {
    const response = JSON.parse(line);
    return [response.id, response];
  }));
  function result(id) {
    const response = responses.get(id);
    assert.ok(response?.result?.structuredContent, JSON.stringify(response?.error));
    return response.result.structuredContent;
  }
  const loaded = result(2);
  assert.equal(loaded.modelId, "ifc-234dddc5411dfc5f");
  assert.equal(loaded.profile.assessRoomConnectivity, true);
  assert.ok(loaded.roomConnectivityDerivationMilliseconds >= 0);
  const count = result(3);
  assert.equal(count.status, "found");
  assert.equal(count.count, 6);
  const rated = result(4);
  assert.equal(rated.status, "found");
  assert.equal(rated.total, 6);
  assert.equal(rated.elements.length, 2);
  assert.equal(rated.page.truncated, true);
  assert.equal(rated.elements[0].claims[0].lexicalValue, "Fire Rating");
  assert.ok(rated.elements[0].claims[0].sourceProperty.includes("IfcPropertySingleValue_"));
  const route = result(5);
  assert.equal(route.status, "route");
  assert.equal(route.spaces.length, 2);
  assert.equal(route.transitions.length, 1);
  assert.equal(route.transitions[0].connectorGuid, "1hOSvn6df7F8_7GcBWlS8Z");
  assert.equal(route.transitions[0].kind, "door");
  assert.ok(route.transitions[0].evidence.length >= 2);
  const graph = responses.get(6)?.result?.contents?.[0]?.text;
  assert.ok(graph?.includes("connectivity:Transition"), "connectivity RDF resource is readable");
  assert.ok(["found", "empty"].includes(result(7).status));
  const sparqlCount = result(8);
  assert.equal(Number(sparqlCount.rows[0].count.value), 6);
  const sparqlRated = result(9);
  assert.equal(sparqlRated.rows.length, 6);
  assert.equal(result(10).closed, true);
  console.log(JSON.stringify({ doorCount: count.count, ratedDoors: rated.total,
    route: route.transitions.map((transition) => transition.connectorGuid),
    derivationMilliseconds: loaded.roomConnectivityDerivationMilliseconds,
    queryMilliseconds: { count: count.queryMilliseconds,
      propertyFilter: rated.queryMilliseconds, route: route.queryMilliseconds,
      savedSparqlCount: sparqlCount.queryMilliseconds,
      savedSparqlFilter: sparqlRated.queryMilliseconds } }));
});
