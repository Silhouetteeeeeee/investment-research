const test = require("node:test");
const assert = require("node:assert/strict");
const { safeHttpUrl } = require("./safe-url.js");

test("keeps http and https urls", () => {
  assert.equal(safeHttpUrl("https://example.com/a?b=1"), "https://example.com/a?b=1");
  assert.equal(safeHttpUrl("http://example.com/a"), "http://example.com/a");
  assert.equal(safeHttpUrl("  HTTPS://Example.com/A  "), "https://example.com/A");
});

test("rejects non-http schemes and empty values", () => {
  assert.equal(safeHttpUrl("javascript:alert(1)"), "");
  assert.equal(safeHttpUrl("JavaScript:alert(1)"), "");
  assert.equal(safeHttpUrl("data:text/html,<script>alert(1)</script>"), "");
  assert.equal(safeHttpUrl("file:///etc/passwd"), "");
  assert.equal(safeHttpUrl(" javascript:alert(1)"), "");
  assert.equal(safeHttpUrl(""), "");
  assert.equal(safeHttpUrl(null), "");
});
