import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const wrangler = readFileSync(new URL("../wrangler.jsonc", import.meta.url), "utf8");

test("Git-deployed Worker config retains non-secret GitHub App identifiers", () => {
  assert.match(wrangler, /"GITHUB_APP_ID"\s*:\s*"5812622"/);
  assert.match(wrangler, /"GITHUB_INSTALLATION_ID"\s*:\s*"183215243"/);
  assert.doesNotMatch(wrangler, /GITHUB_APP_PRIVATE_KEY|PAPER_SCHEDULER_CALLBACK_TOKEN|SCHEDULER_DRY_RUN_TOKEN/);
});

test("Git-deployed Worker config retains the three weekday cron slots", () => {
  assert.match(wrangler, /"10 2 \* \* 2-6"/);
  assert.match(wrangler, /"40 2 \* \* 2-6"/);
  assert.match(wrangler, /"10 3 \* \* 2-6"/);
});
