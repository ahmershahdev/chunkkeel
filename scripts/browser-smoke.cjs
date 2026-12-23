const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const { chromium, firefox, webkit } = require(
  process.env.PLAYWRIGHT_MODULE || "playwright",
);
const instrumentBranches = process.env.CHUNKKEEL_BRANCH_COVERAGE === "true";
const sourcePath = "src/main/resources/static/assets/console.js";

const origin = process.env.CHUNKKEEL_URL || "http://127.0.0.1:8080";
const username = process.env.CHUNKKEEL_USER || "operator";
const password = process.env.CHUNKKEEL_PASSWORD;
const axeSource = fs.readFileSync(
  process.env.AXE_SOURCE || require.resolve("axe-core/axe.min.js"),
  "utf8",
);
const screenshots = process.env.CHUNKKEEL_SCREENSHOTS || "test-results/browser";
const runId = crypto.randomUUID().slice(0, 8);

if (
  !password ||
  !["127.0.0.1", "localhost", "[::1]"].includes(new URL(origin).hostname)
) {
  throw new Error(
    "Supply CHUNKKEEL_PASSWORD and a dedicated loopback CHUNKKEEL_URL.",
  );
}

fs.mkdirSync(screenshots, { recursive: true });

async function audit(page, label) {
  await page.evaluate(axeSource);
  const violations = await page.evaluate(async () => {
    const result = await axe.run(document, {
      runOnly: {
        type: "tag",
        values: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"],
      },
    });
    return result.violations.map(({ id, impact, nodes }) => ({
      id,
      impact,
      nodes: nodes.map((node) => node.target),
    }));
  });
  console.log(
    `${label}: ${violations.length} automated accessibility violations`,
  );
  assert.deepEqual(violations, [], JSON.stringify(violations));
}

async function noOverflow(page) {
  const width = await page.evaluate(() => ({
    actual: document.documentElement.scrollWidth,
    viewport: window.innerWidth,
  }));
  assert.ok(
    width.actual <= width.viewport + 1,
    `Horizontal document overflow: ${JSON.stringify(width)}`,
  );
}

async function capture(page, name, fullPage = false) {
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({
    path: path.join(screenshots, `${name}.png`),
    fullPage,
    animations: "disabled",
  });
}

function summarizeCoverage(entry) {
  const ranges = entry.functions.flatMap((fn) => fn.ranges);
  const boundaries = [
    ...new Set(ranges.flatMap((range) => [range.startOffset, range.endOffset])),
  ].sort((a, b) => a - b);
  let coveredCodeUnits = 0;
  for (let i = 1; i < boundaries.length; i++) {
    const start = boundaries[i - 1];
    const end = boundaries[i];
    const innermost = ranges
      .filter((range) => range.startOffset <= start && range.endOffset >= end)
      .sort(
        (a, b) =>
          a.endOffset - a.startOffset - (b.endOffset - b.startOffset) ||
          a.count - b.count,
      )[0];
    if (innermost?.count > 0) coveredCodeUnits += end - start;
  }
  return {
    asset: new URL(entry.url).pathname,
    coveredCodeUnits,
    sourceCodeUnits: entry.source.length,
  };
}

async function browserJourney(browserType, engineName) {
  const browser = await browserType.launch({ headless: true });
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    acceptDownloads: true,
  });
  const page = await context.newPage();
  page.setDefaultTimeout(30000);
  try {
    if (instrumentBranches) {
      const { createInstrumenter } = require("istanbul-lib-instrument");
      const instrumenter = createInstrumenter({
        coverageGlobalScope: "globalThis",
        coverageGlobalScopeFunc: false,
      });
      const original = fs.readFileSync(sourcePath, "utf8");
      const instrumented = instrumenter.instrumentSync(original, sourcePath);
      await page.route("**/assets/console.js", async (route) => {
        const response = await route.fetch();
        assert.equal(
          await response.text(),
          original,
          "Running console source must match the coverage target",
        );
        await route.fulfill({
          status: 200,
          contentType: "application/javascript",
          body: instrumented,
        });
      });
    }
    if (engineName === "chromium" && !instrumentBranches)
      await page.coverage.startJSCoverage({ resetOnNavigation: false });
    await page.goto(origin);
    await page.getByRole("heading", { level: 1 }).waitFor();
    await page.evaluate(() => document.fonts.ready);
    await noOverflow(page);
    if (engineName === "chromium") {
      await audit(page, "Landing desktop");
      await capture(page, "home-desktop");
      await page.setViewportSize({ width: 390, height: 844 });
      await noOverflow(page);
      await audit(page, "Landing mobile");
      await capture(page, "home-mobile");
      await page.setViewportSize({ width: 320, height: 800 });
      await noOverflow(page);
      await page.setViewportSize({ width: 1440, height: 900 });
    }
    await page.goto(`${origin}/docs`);
    assert.equal(
      await page.getByRole("heading", { level: 1 }).innerText(),
      "Documentation",
    );
    if (engineName === "chromium") {
      await audit(page, "Documentation desktop");
      await page.setViewportSize({ width: 390, height: 844 });
      await noOverflow(page);
      await audit(page, "Documentation mobile");
      await page.setViewportSize({ width: 1440, height: 900 });
    }
    await page.goto(`${origin}/login`);
    if (engineName === "chromium") await audit(page, "Login");
    await page.getByLabel("Username").fill(username);
    await page.getByLabel("Password").fill(password);
    await page.getByRole("button", { name: "Sign in" }).click();
    await page.waitForURL("**/console");
    await page.getByText("Connected", { exact: true }).waitFor();
    if (username === "operator")
      await page.locator("#operator-diagnostics").waitFor();
    else {
      assert.equal(
        await page.locator("#operator-diagnostics").isVisible(),
        false,
      );
      assert.equal(
        await page.getByRole("button", { name: "Take offline" }).count(),
        0,
      );
    }

    const name = `browser-${engineName}-${runId}.bin`;
    const payload =
      engineName === "chromium"
        ? Buffer.alloc(5 * 1024 * 1024, 71)
        : Buffer.from(`fixture ${engineName}`);
    await page
      .getByRole("button", { name: "Upload object", exact: true })
      .click();
    await page.locator("#file").setInputFiles({
      name,
      mimeType: "application/octet-stream",
      buffer: payload,
    });
    if (engineName === "chromium") {
      const interruptedPart = "**/api/uploads/*?offset=4194304";
      await page.route(interruptedPart, (route) => route.abort());
      await page.locator("#upload-submit").click();
      await page
        .getByText("Retry to resume this upload.", { exact: false })
        .waitFor();
      await page.unroute(interruptedPart);
      assert.equal(
        await page.locator("#upload-progress").getAttribute("max"),
        "100",
      );
    }
    await page.locator("#upload-submit").click();
    await page
      .getByText(`${name} uploaded as version 1.`, { exact: true })
      .waitFor();
    const row = page.getByRole("row").filter({ hasText: name });
    await row.waitFor();
    const download = page.waitForEvent("download");
    await row.getByRole("button", { name: `Download ${name}` }).click();
    const artifact = await download;
    assert.equal(await artifact.failure(), null);
    assert.deepEqual(fs.readFileSync(await artifact.path()), payload);
    await row.getByRole("button", { name: `View versions of ${name}` }).click();
    await page.getByText("Version 1 · Current", { exact: true }).waitFor();
    await page.getByText("Integrity details", { exact: true }).click();
    await page.getByRole("button", { name: "Inspect Merkle proof" }).click();
    await page
      .getByText("Proof verified against manifest root", { exact: true })
      .waitFor();
    if (engineName === "chromium") {
      await page.getByRole("button", { name: "Temporary link" }).click();
      const input = page.getByLabel("Temporary download link for version 1");
      await input.waitFor();
      const shared = await fetch(await input.inputValue());
      assert.equal(shared.status, 200);
      assert.deepEqual(Buffer.from(await shared.arrayBuffer()), payload);
      await page.setViewportSize({ width: 390, height: 844 });
      await noOverflow(page);
      await audit(page, "Mobile version and proof dialog");
      await capture(page, "version-mobile");
      await page.locator("#versions-dialog").evaluate((dialog) => {
        dialog.scrollTop = dialog.scrollHeight;
      });
      const closeBounds = await page
        .getByRole("button", { name: "Close versions" })
        .boundingBox();
      assert.ok(
        closeBounds &&
          closeBounds.y >= 0 &&
          closeBounds.y + closeBounds.height <= 844,
        "Version dialog close control must remain in the mobile viewport",
      );
      await page.setViewportSize({ width: 1440, height: 900 });
    }
    await page.getByRole("button", { name: "Close versions" }).click();

    if (
      engineName === "chromium" &&
      process.env.CHUNKKEEL_LIFECYCLE === "true"
    ) {
      await page.setViewportSize({ width: 390, height: 844 });
      await row
        .getByRole("button", { name: `View versions of ${name}` })
        .click();
      await page.getByRole("button", { name: "Upload new version" }).click();
      assert.equal(
        await page.locator("#object-name").getAttribute("readonly"),
        "",
      );
      await page.locator("#file").setInputFiles({
        name: "replacement.bin",
        mimeType: "application/octet-stream",
        buffer: Buffer.from("replacement"),
      });
      assert.equal(await page.locator("#object-name").inputValue(), name);
      await audit(page, "Mobile replacement upload");
      await capture(page, "upload-mobile");
      await page.locator("#upload-submit").click();
      await page
        .getByText(`${name} uploaded as version 2.`, { exact: true })
        .waitFor();
      await row
        .getByRole("button", { name: `View versions of ${name}` })
        .click();
      await page.getByText("Version 2 · Current", { exact: true }).waitFor();
      await page
        .getByRole("button", { name: "Delete object", exact: true })
        .click();
      await page.locator("#confirm-action").click();
      await page.getByText(`${name} deleted.`, { exact: true }).waitFor();
      await page.getByLabel("Show deleted").check();
      await row
        .getByRole("button", { name: `View versions of ${name}` })
        .click();
      await page
        .getByText("Version 3 · Deleted · Current", { exact: true })
        .waitFor();
      const original = page
        .locator(".version-entry")
        .filter({ has: page.getByText("Version 1", { exact: true }) });
      await original.getByRole("button", { name: "Restore version" }).click();
      await page.locator("#confirm-action").click();
      await page
        .getByText(`${name} restored as version 4.`, { exact: true })
        .waitFor();
      await row
        .getByRole("button", { name: `View versions of ${name}` })
        .click();
      await page.getByText("Version 4 · Current", { exact: true }).waitFor();
      await page.getByRole("button", { name: "Prune older versions" }).click();
      await page.locator("#confirm-action").click();
      await page.getByText("1 retained version", { exact: true }).waitFor();
      await page.getByRole("button", { name: "Close versions" }).click();
      const restoredDownload = page.waitForEvent("download");
      await row.getByRole("button", { name: `Download ${name}` }).click();
      assert.deepEqual(
        fs.readFileSync(await (await restoredDownload).path()),
        payload,
      );
      await page.setViewportSize({ width: 1440, height: 900 });
      console.log(
        `${username}: mobile replacement, deletion, restoration, pruning and restored bytes passed`,
      );
    }

    if (engineName === "chromium") {
      if (
        username === "operator" &&
        process.env.CHUNKKEEL_OPERATIONS === "true"
      ) {
        const node = page.locator('[data-node="keel-01"]');
        await node
          .getByRole("button", { name: "Take offline keel-01" })
          .click();
        await page.locator("#confirm-action").click();
        await node
          .getByRole("button", { name: "Bring online keel-01" })
          .waitFor();
        await node
          .getByRole("button", { name: "Bring online keel-01" })
          .click();
        await page.locator("#confirm-action").click();
        await node
          .getByRole("button", { name: "Take offline keel-01" })
          .waitFor();
        await page.getByRole("button", { name: "Repair replicas" }).click();
        await page.getByText("Repair complete.", { exact: false }).waitFor();
        await page.getByRole("button", { name: "Run scrub batch" }).click();
        await page.getByText("Scrub checked", { exact: false }).waitFor();
        await page.getByRole("button", { name: "Collect garbage" }).click();
        await page.locator("#confirm-action").click();
        await page
          .getByText("unreferenced replica files removed.", { exact: false })
          .waitFor();
        await page
          .locator("#operator-diagnostics")
          .getByText("Operator diagnostics")
          .click();
        await page.getByText("LRU metadata cache", { exact: false }).waitFor();
        console.log(
          "Operator node membership, repair, scrub, garbage collection and diagnostics passed",
        );
      }
      await page
        .getByRole("combobox", { name: "Appearance" })
        .selectOption("light");
      await audit(page, "Console light desktop");
      await capture(page, "console-desktop");
      await page.locator("#replicas").screenshot({
        path: path.join(screenshots, "replicas-desktop.png"),
        animations: "disabled",
      });
      await capture(page, "console-full", true);
      await page.setViewportSize({ width: 390, height: 844 });
      await noOverflow(page);
      await audit(page, "Console light mobile");
      await capture(page, "console-mobile");
      await page
        .getByRole("navigation", { name: "Console navigation" })
        .getByRole("link", { name: "Replicas" })
        .click();
      await page.waitForFunction(() => {
        const heading = document
          .querySelector("#replicas h2")
          .getBoundingClientRect();
        return heading.top >= 120 && heading.top <= 155;
      });
      await page.screenshot({
        path: path.join(screenshots, "replicas-mobile.png"),
        animations: "disabled",
      });
      await page
        .getByRole("navigation", { name: "Console navigation" })
        .getByRole("link", { name: "Overview" })
        .click();
      await capture(page, "console-mobile-full", true);
      await page.locator("#account-toggle").click();
      await page.getByRole("combobox", { name: "Appearance" }).waitFor();
      await audit(page, "Mobile account menu");
      await capture(page, "account-mobile");
      await page.keyboard.press("Escape");
      assert.equal(
        await page.locator("#account-toggle").getAttribute("aria-expanded"),
        "false",
      );
      await page.setViewportSize({ width: 320, height: 800 });
      await noOverflow(page);
      await page.setViewportSize({ width: 768, height: 1024 });
      await noOverflow(page);
      await capture(page, "console-tablet");
      await page.setViewportSize({ width: 1440, height: 900 });
      await page
        .getByRole("combobox", { name: "Appearance" })
        .selectOption("dark");
      await page.evaluate(() =>
        Promise.all(
          document
            .getAnimations()
            .map((animation) => animation.finished.catch(() => {})),
        ),
      );
      await audit(page, "Console dark desktop");
      await capture(page, "console-dark");
    }
    if (instrumentBranches) {
      const coverage = await page.evaluate(() => globalThis.__coverage__);
      assert.ok(
        coverage?.[sourcePath],
        "Branch instrumentation must execute in the console",
      );
      fs.writeFileSync(
        path.join(screenshots, `branch-${username}-${engineName}.json`),
        JSON.stringify(coverage),
      );
    }
    if (engineName === "chromium" && !instrumentBranches) {
      const coverage = (await page.coverage.stopJSCoverage()).filter(
        (entry) => entry.source && entry.url.startsWith(`${origin}/assets/`),
      );
      const observed = coverage.map(summarizeCoverage);
      assert.ok(
        observed.some(
          (entry) =>
            entry.asset === "/assets/console.js" && entry.coveredCodeUnits > 0,
        ),
        "Console coverage must be collected before navigation",
      );
      fs.writeFileSync(
        path.join(screenshots, "javascript-coverage.json"),
        JSON.stringify(observed, null, 2),
      );
      console.log(
        `Chromium ${username} JavaScript coverage: ${JSON.stringify(observed)}`,
      );
    }
    await page.getByRole("button", { name: "Sign out" }).click();
    await page.waitForURL(/\/login\?logout$/);
    console.log(
      `${engineName}: sign-in, upload, verified download, version history and sign-out passed`,
    );
  } finally {
    await browser.close();
  }
}

(async () => {
  for (const [engine, name] of [
    [chromium, "chromium"],
    [firefox, "firefox"],
    [webkit, "webkit"],
  ])
    if (
      !process.env.CHUNKKEEL_BROWSER_ENGINE ||
      name === process.env.CHUNKKEEL_BROWSER_ENGINE
    )
      await browserJourney(engine, name);
})().catch((error) => {
  console.error(error.message);
  process.exitCode = 1;
});
