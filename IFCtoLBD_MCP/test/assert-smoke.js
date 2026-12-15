"use strict";

const assert = require("assert");
const fs = require("fs");
const path = require("path");
const readline = require("readline");
const { spawn } = require("child_process");

const requests = fs.readFileSync(path.join(__dirname, "smoke-input.jsonl"), "utf8")
  .trim().split(/\r?\n/);
const server = spawn(process.execPath, [path.join(__dirname, "../src/server.js")], {
  stdio: ["pipe", "pipe", "inherit"],
});
const responses = [];
let nextRequest = 0;
let modelId;
let reportId;

function sendNext() {
  if (nextRequest === requests.length) {
    server.stdin.end();
    return;
  }
  const request = requests[nextRequest++]
    .replaceAll("__MODEL_ID__", modelId || "__MODEL_ID__")
    .replaceAll("__REPORT_ID__", reportId || "__REPORT_ID__");
  assert(!request.includes("__MODEL_ID__"), "load_ifc did not return a model ID");
  assert(!request.includes("__REPORT_ID__"), "validate_model did not return a report ID");
  server.stdin.write(request + "\n");
}

readline.createInterface({ input: server.stdout }).on("line", (line) => {
  const response = JSON.parse(line);
  responses.push(response);
  if (response.id === 4) {
    modelId = response.result?.structuredContent?.modelId;
  } else if (response.id === 10) {
    reportId = response.result?.structuredContent?.reportId;
  }
  sendNext();
});

server.on("error", (error) => { throw error; });
server.on("close", (code) => {
  assert.strictEqual(code, 0, "MCP server exited unsuccessfully");
  assert.strictEqual(responses.length, requests.length, "MCP server did not answer every request");

  const byId = new Map(responses.map((response) => [response.id, response]));

  assert.strictEqual(byId.get(1).result.serverInfo.name, "ifctolbd-mcp");
  const toolNames = byId.get(2).result.tools.map((tool) => tool.name);
  assert(toolNames.includes("convert_ifc_to_lbd"));
  assert(toolNames.includes("list_ifc_elements_with_properties"));
  assert(toolNames.includes("list_ifc_elements_with_geometry"));
  assert(toolNames.includes("get_storey_floorplans"));
  assert(toolNames.includes("load_ifc"));
  assert(toolNames.includes("describe_model"));
  assert(toolNames.includes("close_model"));
  assert(toolNames.includes("compare_revisions"));
  assert(toolNames.includes("get_capabilities"));
  assert(toolNames.includes("get_property_evidence"));
  assert(toolNames.includes("find_elements"));
  assert(toolNames.includes("inspect_element"));
  assert(toolNames.includes("get_linked_records"));
  assert(toolNames.includes("inspect_link_coverage"));
  assert(toolNames.includes("list_unresolved_mappings"));
  assert(toolNames.includes("explain_external_link"));
  assert(toolNames.includes("report_identifier_policy"));
  assert(byId.get(3).result.content[0].text.includes('"triples"'));
  const firstLoad = byId.get(4).result.structuredContent;
  const secondLoad = byId.get(5).result.structuredContent;
  assert.strictEqual(firstLoad.modelId, secondLoad.modelId);
  assert.strictEqual(firstLoad.cacheHit, false);
  assert.strictEqual(secondLoad.cacheHit, true);
  assert.match(firstLoad.checksum, /^[a-f0-9]{64}$/);
  assert.notStrictEqual(firstLoad.schema, "unknown");
  assert.strictEqual(byId.get(6).result.structuredContent.rows.length, 2);
  assert.strictEqual(typeof byId.get(6).result.structuredContent.page.nextCursor, "string");
  assert.strictEqual(byId.get(7).result.contents[0].mimeType, "text/turtle");
  assert(byId.get(7).result.contents[0].text.length > 0);
  assert.strictEqual(byId.get(8).result.isError, true);
  assert.strictEqual(byId.get(8).result.structuredContent.error.code, "QUERY_REJECTED");
  assert.strictEqual(byId.get(9).result.isError, true);
  assert.strictEqual(byId.get(9).result.structuredContent.error.code, "PATH_NOT_ALLOWED");
  assert.strictEqual(byId.get(10).result.structuredContent.dataModified, false);
  assert.strictEqual(typeof byId.get(10).result.structuredContent.conforms, "boolean");
  assert(Array.isArray(byId.get(11).result.structuredContent.violations));
  assert(byId.get(12).result.contents[0].text.includes("ValidationReport"));
  assert(byId.get(13).result.contents[0].text.includes("Conversion"));
  assert.strictEqual(byId.get(14).result.contents[0].mimeType, "text/turtle");
  assert(["found", "empty"].includes(byId.get(17).result.structuredContent.status));
  assert.strictEqual(byId.get(18).result.structuredContent.dataModified, false);
  assert.strictEqual(typeof byId.get(18).result.structuredContent.summary, "string");
  assert.strictEqual(byId.get(15).result.structuredContent.closed, true);
  assert.strictEqual(byId.get(16).result.structuredContent.evidence.recommendedProfile, "evidence");
  assert(byId.get(16).result.structuredContent.errors.includes("PROPERTY_NOT_FOUND"));
});

sendNext();
