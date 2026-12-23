const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { chromium } = require("playwright");
const { createInstrumenter } = require("istanbul-lib-instrument");
const { createCoverageMap } = require("istanbul-lib-coverage");

const sourcePath = "src/main/resources/static/assets/console.js";
const output =
  process.env.CHUNKKEEL_COVERAGE_DIR || "test-results/console-coverage";
const source = fs.readFileSync(sourcePath, "utf8");
const instrumented = createInstrumenter({
  coverageGlobalScope: "globalThis",
  coverageGlobalScopeFunc: false,
}).instrumentSync(source, sourcePath);
const html = fs
  .readFileSync("src/main/resources/pages/console.html", "utf8")
  .replaceAll("{{nonce}}", "fixture")
  .replaceAll("{{csrf}}", "fixture")
  .replaceAll("{{role}}", "Operator")
  .replaceAll("{{username}}", "operator");
const origin = "http://127.0.0.1:8787";
const created = "2026-01-01T00:00:00Z";
const hash = "a".repeat(64);
const node = {
  id: "keel-01",
  online: true,
  expectedChunks: 0,
  verifiedChunks: 0,
  missingChunks: 0,
  excessChunks: 0,
  storedBytes: 0,
  quarantinedChunks: 0,
  expectedRoot: hash,
  verifiedRoot: hash,
};
const overview = {
  objects: 0,
  logicalBytes: 0,
  uniqueBytes: 0,
  physicalBytes: 0,
  uniqueChunks: 0,
  degradedChunks: 0,
  nodes: [node, { ...node, id: "keel-02", online: false }],
  membershipEpoch: 1,
  networked: false,
  quotaBytes: 1024,
  chunkingMode: "rolling",
  scrub: {
    deferred: true,
    inProgress: false,
    lastRun: null,
    lastCompleted: null,
  },
};
const item = {
  name: "fixture.txt",
  size: 1,
  version: 1,
  created,
  sha256: hash,
  chunkCount: 1,
  deleted: false,
};
const version = { ...item, merkleRoot: hash, restoredFrom: null };
const defaults = {
  "GET:/api/overview": overview,
  "GET:/api/objects": { total: 0, items: [] },
  "GET:/api/nodes/capacity": [
    { id: "keel-01", available: false },
    { id: "removed-node", available: true, availableBytes: 20 },
  ],
  "GET:/api/nodes/cache": { policy: "lru", capacity: 128, hits: 0, misses: 0 },
  "GET:/api/versions": [version],
  "GET:/api/scrub": overview.scrub,
};

async function exercise(page) {
  await page.evaluate(
    ({ defaults, overview, item, version, hash }) => {
      const replies = new Map();
      const calls = [];
      const enqueue = (key, ...responses) =>
        replies.set(key, [...(replies.get(key) || []), ...responses]);
      const reply =
        (data, status = 200) =>
        () =>
          new Response(JSON.stringify(data), {
            status,
            headers: { "Content-Type": "application/json" },
          });
      const fail = (message = "", status = 503) => reply({ message }, status);
      const reject =
        (message = "") =>
        () =>
          Promise.reject(new Error(message));
      function deferred() {
        let resolve, reject;
        const promise = new Promise((a, b) => {
          resolve = a;
          reject = b;
        });
        return { promise, resolve, reject };
      }
      window.fetch = async (url, options = {}) => {
        const key = `${options.method || "GET"}:${new URL(url, location.origin).pathname}`;
        calls.push({ key, url: String(url), options });
        const queued = replies.get(key);
        if (queued?.length) return queued.shift()();
        if (key in defaults) return reply(defaults[key])();
        throw new Error(`Unexpected simulated request ${key}`);
      };
      const verify = (condition, message) => {
        if (!condition) throw new Error(message);
      };
      const pause = () => new Promise((resolve) => setTimeout(resolve, 0));
      const eventually = async (predicate, message) => {
        for (let i = 0; i < 200; i++) {
          if (predicate()) return;
          await new Promise((resolve) => setTimeout(resolve, 5));
        }
        throw new Error(message);
      };
      const click = (element) =>
        element.dispatchEvent(
          new MouseEvent("click", { bubbles: true, cancelable: true }),
        );
      const closeConfirm = async (value) => {
        const dialog = $("confirm-dialog");
        const closed = new Promise((resolve) =>
          dialog.addEventListener("close", resolve, { once: true }),
        );
        dialog.close(value);
        await closed;
        await pause();
      };
      const formSubmit = () =>
        $("upload-form").dispatchEvent(
          new Event("submit", { bubbles: true, cancelable: true }),
        );
      const setFile = (file) => {
        const files = new DataTransfer();
        files.items.add(file);
        $("file").files = files.files;
        $("file").dispatchEvent(new Event("change"));
      };
      window.fixtures = {
        replies,
        calls,
        enqueue,
        reply,
        fail,
        reject,
        deferred,
        verify,
        pause,
        eventually,
        click,
        closeConfirm,
        formSubmit,
        setFile,
        overview,
        item,
        version,
        hash,
      };
    },
    { defaults, overview, item, version, hash },
  );

  await page.evaluate(async () => {
    const f = window.fixtures;
    f.verify(
      formatBytes(Number.NaN) === "—" &&
        formatBytes(-1) === "—" &&
        formatBytes(0) === "0 B",
      "Invalid/empty byte values",
    );
    const randomUUID = crypto.randomUUID;
    Object.defineProperty(crypto, "randomUUID", {
      value: undefined,
      configurable: true,
    });
    f.verify(
      /^[a-f0-9-]{36}$/.test(operationId()),
      "UUID fallback must produce a suitable identifier",
    );
    Object.defineProperty(crypto, "randomUUID", {
      value: randomUUID,
      configurable: true,
    });
    showStatus("Default location");
    f.verify(
      $("status").textContent === "Default location",
      "Default status area",
    );
    f.verify(
      $("theme").value === "system",
      "Invalid saved theme falls back to system",
    );
    f.verify(
      $("chunking-mode").textContent.startsWith("Rolling"),
      "Rolling chunk label",
    );
    f.verify($("node-mode").textContent.includes("local"), "Local node label");
    f.verify(
      $("scrub-count").textContent.includes("Awaiting"),
      "Empty scrub state",
    );
    f.verify(
      $("object-rows").textContent.includes("No objects yet"),
      "Initial empty namespace",
    );
    $("search").value = "absent";
    await loadObjects();
    f.verify(
      $("object-rows").textContent.includes("No objects match"),
      "Empty search state",
    );
    $("search").value = "";
    f.enqueue("GET:/api/overview", f.reject("network failure"));
    await loadOverview();
    f.verify(
      $("connection").textContent.includes("Disconnected"),
      "Connection failure indicator",
    );
    $("node-cards").replaceChildren();
    f.enqueue("GET:/api/overview", f.reject());
    await loadOverview();
    f.verify(
      $("node-cards").textContent.includes("Unable to check"),
      "Initial overview recovery state",
    );
    const old = f.deferred();
    f.enqueue("GET:/api/overview", () => old.promise);
    const outdated = loadOverview();
    await loadOverview();
    old.resolve(f.reply({ ...f.overview, objects: 99 })());
    await outdated;
    f.verify(
      $("object-count").textContent === "0",
      "Stale overview must not overwrite fresh data",
    );
    const oldFailure = f.deferred();
    f.enqueue("GET:/api/overview", () => oldFailure.promise);
    const staleFailure = loadOverview();
    await loadOverview();
    oldFailure.reject(new Error("stale"));
    await staleFailure;
    f.verify(
      state.online,
      "Stale failed overview must not disconnect fresh state",
    );
    renderScrub({
      deferred: false,
      inProgress: true,
      lastRun: true,
      checkedChunks: 1,
      repairedReplicas: 0,
      unavailableChunks: 0,
    });
    f.verify(
      $("scrub-detail").textContent.includes("in progress"),
      "Running scrub state",
    );
    renderScrub({
      deferred: false,
      inProgress: false,
      lastRun: null,
      lastCompleted: null,
    });
    f.verify(
      $("scrub-detail").textContent.includes("has not completed a sweep"),
      "Initial scrub state before its first scheduled run",
    );
    const previous = state.overviewRevision;
    const delayed = f.deferred();
    f.enqueue("GET:/api/nodes/capacity", () => delayed.promise);
    const diagnostic = loadDiagnostics(previous);
    state.overviewRevision++;
    delayed.resolve(f.reply([])());
    await diagnostic;
    f.enqueue("GET:/api/nodes/capacity", f.fail("telemetry unavailable"));
    await loadDiagnostics(state.overviewRevision);
    f.verify(
      $("cache-detail").textContent.includes("unavailable"),
      "Current diagnostic error",
    );
    const delayedFailure = f.deferred();
    f.enqueue("GET:/api/nodes/capacity", () => delayedFailure.promise);
    const staleDiagnostic = loadDiagnostics(state.overviewRevision);
    state.overviewRevision++;
    delayedFailure.reject(new Error("stale"));
    await staleDiagnostic;
    f.enqueue(
      "GET:/api/overview",
      f.reply({
        ...f.overview,
        scrub: {
          deferred: false,
          inProgress: true,
          lastRun: true,
          checkedChunks: 1,
          repairedReplicas: 0,
          unavailableChunks: 0,
        },
      }),
    );
    await loadOverview();
    f.verify(
      $("chunking-mode").textContent.includes("Rolling"),
      "Refresh succeeds after diagnostic failure",
    );
    state.page = 1;
    f.enqueue(
      "GET:/api/objects",
      f.reply({ total: 1, items: [] }),
      f.reply({ total: 1, items: [f.item] }),
    );
    await loadObjects();
    f.verify(
      state.page === 0 && $("object-rows").textContent.includes("fixture.txt"),
      "Page recovered after last item removed",
    );
    f.enqueue("GET:/api/objects", f.fail("Listing unavailable"));
    await loadObjects();
    f.verify(
      $("table-summary").textContent === "Unavailable",
      "Listing error is visible",
    );
    const oldList = f.deferred();
    f.enqueue("GET:/api/objects", () => oldList.promise);
    const staleList = loadObjects();
    await loadObjects();
    oldList.reject(new Error("stale"));
    await staleList;
    f.verify(
      $("table-summary").textContent === "0 objects",
      "Stale listing failure must be ignored",
    );
    f.enqueue("GET:/api/failure", f.fail("explicit", 409), f.reply({}, 503));
    for (const expected of ["explicit", "Request failed (503)"]) {
      try {
        await api("failure");
        throw new Error("Expected rejection");
      } catch (error) {
        f.verify(
          error.message.includes(expected),
          "API error detail and fallback",
        );
      }
    }
  });

  await page.evaluate(async () => {
    const f = window.fixtures;
    await loadOverview();
    await f.pause();
    const nodeButton = () =>
      $("node-cards").querySelector('[data-node="keel-01"] button');
    f.click(nodeButton());
    await f.closeConfirm("cancel");
    f.enqueue(
      "POST:/api/nodes/keel-01",
      f.fail("membership changed", 409),
      f.fail("node unavailable"),
    );
    f.click(nodeButton());
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("replicas-status").textContent.includes("membership changed"),
      "Stale epoch error not rendered",
    );
    await f.eventually(
      () => !$("node-cards").querySelector("button").disabled,
      "Node control not restored",
    );
    f.click(nodeButton());
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("replicas-status").textContent.includes("node unavailable"),
      "Node failure not rendered",
    );
    f.click($("collect"));
    await f.closeConfirm("cancel");
    f.enqueue("POST:/api/scrub", f.reply({ deferred: true }));
    f.click($("scrub"));
    await f.eventually(
      () => $("replicas-status").textContent.includes("deferred"),
      "Deferred scrub result",
    );
    f.enqueue("POST:/api/repair", f.fail("repair unavailable"));
    f.click($("repair"));
    await f.eventually(
      () => $("replicas-status").textContent.includes("repair unavailable"),
      "Maintenance error",
    );
    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Tab" }));
    window.dispatchEvent(new Event("offline"));
    f.verify(!state.online, "Offline event");
    window.dispatchEvent(new Event("online"));
    await f.eventually(() => state.online, "Reconnect refresh");
    const tick = window.coverageTicks[0];
    const before = f.calls.length;
    Object.defineProperty(document, "hidden", {
      value: true,
      configurable: true,
    });
    await tick();
    Object.defineProperty(document, "hidden", {
      value: false,
      configurable: true,
    });
    state.online = false;
    await tick();
    state.online = true;
    state.uploading = true;
    await tick();
    state.uploading = false;
    f.verify(
      f.calls.length === before,
      "Polling must pause while hidden, offline or uploading",
    );
    await tick();
    f.verify(
      f.calls.length === before + 1,
      "Polling requests scrub status when available",
    );
    f.enqueue("GET:/api/scrub", f.reject("temporary polling error"));
    await tick();
  });

  await page.evaluate(async () => {
    const f = window.fixtures;
    openUpload();
    f.formSubmit();
    f.verify(
      $("upload-error").textContent.includes("Choose a file"),
      "Missing file validation",
    );
    const file = new File([new Uint8Array([1, 2])], "fixture.txt");
    f.setFile(file);
    const form = new FormData($("upload-form"));
    const subtle = crypto.subtle;
    Object.defineProperty(crypto, "subtle", {
      value: undefined,
      configurable: true,
    });
    try {
      await uploadFile(form, file);
      throw new Error("Expected secure context failure");
    } catch (error) {
      f.verify(error.message.includes("HTTPS"), "Secure-context requirement");
    }
    Object.defineProperty(crypto, "subtle", {
      value: subtle,
      configurable: true,
    });
    f.enqueue(
      "POST:/api/uploads",
      f.reply({ id: "staged", offset: 0, partBytes: 1 }),
    );
    f.enqueue("PUT:/api/uploads/staged", f.reply({ id: "staged", offset: 0 }));
    try {
      await uploadFile(form, file);
      throw new Error("Expected offset rejection");
    } catch (error) {
      f.verify(
        error.message.includes("offset did not advance"),
        "Server offset must advance",
      );
    }
    f.enqueue("DELETE:/api/uploads/staged", f.reply({}));
    $("upload-form").dispatchEvent(new Event("input"));
    await f.pause();
    f.verify(state.uploadSession === null, "Editing cancels active staging");
    state.uploading = true;
    const uploadKey = state.uploadKey;
    $("upload-form").dispatchEvent(new Event("input"));
    state.uploadSession = "active";
    f.formSubmit();
    const cancel = new Event("cancel", { cancelable: true });
    $("upload-dialog").dispatchEvent(cancel);
    $("upload-dialog").dispatchEvent(new Event("close"));
    f.verify(
      cancel.defaultPrevented &&
        state.uploadKey === uploadKey &&
        state.uploadSession === "active",
      "Upload cannot be cancelled or replaced while transferring",
    );
    state.uploading = false;
    state.uploadSession = null;
    $("upload-dialog").dispatchEvent(new Event("cancel", { cancelable: true }));
    updateUploadProgress(0, 0);
    f.verify($("upload-progress").value === 100, "Empty upload is complete");
    f.enqueue("POST:/api/uploads", f.fail("Object already exists", 409));
    f.formSubmit();
    await f.eventually(
      () => $("upload-error").textContent.includes("open Versions"),
      "New object conflict provides replacement guidance",
    );
    $("upload-dialog").close();
    await f.pause();
    openUpload("fixture.txt", 1);
    f.setFile(file);
    f.enqueue("POST:/api/uploads", f.fail("Version conflict", 409));
    f.formSubmit();
    await f.eventually(
      () => $("upload-error").textContent.includes("Retry to resume"),
      "Replacement conflict provides retry guidance",
    );
    $("upload-dialog").close();
    await f.pause();
  });

  await page.evaluate(async () => {
    const f = window.fixtures;
    state.selected = null;
    f.click($("new-version"));
    f.click($("delete-object"));
    f.click($("prune-versions"));
    f.verify(
      !$("upload-dialog").open && !$("confirm-dialog").open,
      "Actions require selected history",
    );
    const delayed = f.deferred();
    f.enqueue("GET:/api/versions", () => delayed.promise);
    const outdated = openVersions("old");
    await openVersions("fixture.txt");
    delayed.resolve(f.reply([f.version])());
    await outdated;
    f.verify(
      state.selected.name === "fixture.txt",
      "Outdated history response ignored",
    );
    f.enqueue("GET:/api/versions", f.fail("history unavailable"));
    await openVersions("failure");
    f.verify(
      $("version-error").textContent === "history unavailable",
      "History request failure is visible",
    );
    const delayedFailure = f.deferred();
    f.enqueue("GET:/api/versions", () => delayedFailure.promise);
    const outdatedFailure = openVersions("old");
    await openVersions("fixture.txt");
    delayedFailure.reject(new Error("stale"));
    await outdatedFailure;
    f.verify(
      $("version-error").textContent === "",
      "Outdated history error ignored",
    );
    const empty = versionEntry(
      "empty.txt",
      { ...f.version, chunkCount: 0, size: 0 },
      1,
    );
    f.verify(
      !empty.querySelector(".proof-controls"),
      "Empty object version has no proof action",
    );
    const proof = proofControls("fixture.txt", { ...f.version, chunkCount: 2 });
    $("versions-dialog").append(proof);
    const input = proof.querySelector("input");
    const action = proof.querySelector("button");
    input.value = 0;
    f.click(action);
    f.verify(
      proof.querySelector(".proof-result").hidden,
      "Invalid chunk number must not request proof",
    );
    input.value = 2;
    f.enqueue(
      "GET:/api/objects/proof",
      f.reply({
        verified: false,
        proof: { index: 1, leafCount: 2, siblings: [f.hash] },
        chunkId: f.hash,
        root: f.hash,
      }),
    );
    f.click(action);
    await f.eventually(
      () => proof.textContent.includes("Proof verification failed"),
      "Invalid proof state",
    );
    f.verify(
      proof.textContent.includes("Left sibling"),
      "Proof direction on right leaf",
    );
    f.enqueue(
      "GET:/api/objects/proof",
      f.reply({
        verified: true,
        proof: { index: 0, leafCount: 1, siblings: [] },
        chunkId: f.hash,
        root: f.hash,
      }),
    );
    f.click(action);
    await f.eventually(
      () => proof.textContent.includes("Proof verified"),
      "Single-leaf proof",
    );
    f.verify(!proof.querySelector("ol"), "Single-leaf proof has no siblings");
    f.enqueue("GET:/api/objects/proof", f.fail("proof unavailable"));
    f.click(action);
    await f.eventually(
      () => proof.textContent.includes("proof unavailable"),
      "Proof error",
    );
    proof.remove();
    const control = document.createElement("button");
    f.enqueue("GET:/api/download", f.reply("binary"));
    await downloadObject("fixture.txt", 1, control);
    f.verify(
      $("version-status").textContent.includes("downloaded"),
      "Download feedback within version dialog",
    );
    f.enqueue("GET:/api/download", f.fail("Missing replica"));
    await downloadObject("fixture.txt", 1, control);
    f.verify(
      $("version-error").textContent === "Missing replica",
      "Download failure in dialog",
    );
    $("versions-dialog").close();
    f.enqueue("GET:/api/download", f.reply({}, 503));
    await downloadObject("fixture.txt", 1, control);
    f.verify(
      $("objects-status").textContent.includes("Download failed (503)"),
      "Download failure outside dialog provides fallback",
    );
    await openVersions("fixture.txt");
    const cancelled = changeVersion("delete", "fixture.txt", 1);
    await f.closeConfirm("cancel");
    await cancelled;
    f.enqueue("POST:/api/objects/delete", f.fail("changed"));
    const failing = changeVersion("delete", "fixture.txt", 1);
    await f.closeConfirm("confirm");
    await failing;
    f.verify(
      $("version-error").textContent === "changed",
      "Version mutation error",
    );
    $("keep-versions").max = 3;
    $("keep-versions").value = 0;
    f.click($("prune-versions"));
    f.verify(
      !$("confirm-dialog").open,
      "Invalid retention must not request confirmation",
    );
    $("keep-versions").value = 2;
    f.click($("prune-versions"));
    f.verify(
      $("confirm-text").textContent.includes("2 retained versions"),
      "Plural retention text",
    );
    await f.closeConfirm("cancel");
    $("versions-dialog").close();
  });

  await page.evaluate(async () => {
    const f = window.fixtures;
    const available = {
      ...f.overview.nodes[0],
      expectedChunks: 2,
      verifiedChunks: 1,
      missingChunks: 1,
      expectedRoot: "b".repeat(64),
    };
    const healthy = {
      ...available,
      id: "keel-03",
      verifiedChunks: 2,
      missingChunks: 0,
      verifiedRoot: available.expectedRoot,
    };
    const network = {
      ...f.overview,
      objects: 2,
      logicalBytes: 1024,
      uniqueBytes: 512,
      degradedChunks: 1,
      networked: true,
      chunkingMode: "fixed",
      nodes: [available, f.overview.nodes[1], healthy],
      scrub: {
        deferred: false,
        inProgress: false,
        lastCompleted: new Date().toISOString(),
        lastRun: true,
        checkedChunks: 2,
        repairedReplicas: 1,
        unavailableChunks: 0,
      },
    };
    f.enqueue("GET:/api/overview", f.reply(network));
    f.enqueue(
      "GET:/api/nodes/capacity",
      f.reply([{ id: "keel-01", available: true, availableBytes: 2048 }]),
    );
    await loadOverview();
    await f.pause();
    f.verify(
      $("node-mode").textContent.includes("network") &&
        $("dedup-detail").textContent.includes("50%") &&
        $("health-detail").textContent.includes("under-replicated"),
      "Network metrics and degraded data",
    );
    f.verify(
      $("node-cards").dataset.layout === "three" &&
        $("node-cards").querySelector("meter") &&
        $("node-cards").textContent.includes("Placement fingerprints differ"),
      "Three-node replica topology and differing roots",
    );
    f.verify(
      $("scrub-detail").textContent.includes("Last completed"),
      "Completed scrub result",
    );
    f.verify(
      $("node-cards").textContent.includes("2 KiB free"),
      "Available disk capacity",
    );
    document.body.dataset.role = "Storage client";
    renderNodes(network.nodes);
    await loadDiagnostics(state.overviewRevision);
    f.verify(
      !$("node-cards").querySelector("button") &&
        !$("node-cards").querySelector(".disk-capacity"),
      "Client view lacks operator controls",
    );
    document.body.dataset.role = "Operator";
    renderNodes(network.nodes);
    f.enqueue("POST:/api/nodes/keel-02", f.reply({}));
    f.click($("node-cards").querySelector('[data-node="keel-02"] button'));
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("replicas-status").textContent.includes("keel-02 is now online"),
      "Bring node online succeeds",
    );
    await f.eventually(
      () => $("metrics").getAttribute("aria-busy") === "false",
      "Overview finishes refreshing",
    );
    f.enqueue("POST:/api/nodes/keel-01", f.reply({}));
    f.click($("node-cards").querySelector('[data-node="keel-01"] button'));
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("replicas-status").textContent.includes("keel-01 is now offline"),
      "Take node offline succeeds",
    );
    await f.eventually(
      () => $("metrics").getAttribute("aria-busy") === "false",
      "Overview finishes refreshing",
    );
    const stale = f.deferred();
    f.enqueue("GET:/api/objects", () => stale.promise);
    const oldListing = loadObjects();
    f.enqueue(
      "GET:/api/objects",
      f.reply({
        total: 2,
        items: [f.item, { ...f.item, name: "removed.txt", deleted: true }],
      }),
    );
    await loadObjects();
    stale.resolve(f.reply({ total: 0, items: [] })());
    await oldListing;
    f.verify(
      $("object-rows").textContent.includes("removed.txt") &&
        $("object-rows").querySelectorAll('button[aria-label^="Download"]')
          .length === 1,
      "Deleted object cannot be downloaded and stale listing is discarded",
    );
    f.enqueue("GET:/api/download", f.reply("binary"));
    f.click($("object-rows").querySelector('button[aria-label^="Download"]'));
    await f.eventually(
      () => $("objects-status").textContent.includes("downloaded"),
      "Row download feedback",
    );

    f.click($("upload-open"));
    f.setFile(new File([new Uint8Array([1, 2])], "created.bin"));
    f.enqueue(
      "POST:/api/uploads",
      f.reply({ id: "successful", offset: 0, partBytes: 1 }),
    );
    f.enqueue(
      "PUT:/api/uploads/successful",
      f.reply({ id: "successful", offset: 1, partBytes: 1 }),
      f.reply({ id: "successful", offset: 2, partBytes: 1 }),
    );
    f.enqueue("POST:/api/uploads/successful/complete", f.reply({ version: 1 }));
    f.formSubmit();
    await f.eventually(
      () => $("objects-status").textContent.includes("uploaded as version 1"),
      "Successful multipart upload",
    );
    await f.eventually(
      () => !state.uploading,
      "Successful upload releases controls",
    );

    const history = [
      { ...f.version, version: 3, deleted: true, size: 0, chunkCount: 0 },
      { ...f.version, version: 2, restoredFrom: 1 },
      f.version,
    ];
    f.enqueue("GET:/api/versions", f.reply(history));
    await openVersions("fixture.txt");
    f.verify(
      !$("retention-controls").hidden &&
        $("delete-object").disabled &&
        $("version-items").textContent.includes("Restored from"),
      "Deleted, historical and restored versions",
    );
    const historyEntry = $("version-items").children[1];
    const share = [...historyEntry.querySelectorAll("button")].find(
      (button) => button.textContent === "Temporary link",
    );
    f.enqueue(
      "POST:/api/download-link",
      f.reply({
        url: "/api/download/signed?token=fixture",
        expires: new Date().toISOString(),
      }),
    );
    f.click(share);
    await f.eventually(
      () =>
        historyEntry
          .querySelector(".temporary-link input")
          .value.includes("token=fixture"),
      "Scoped link display",
    );
    f.enqueue("POST:/api/download-link", f.fail("link unavailable"));
    f.click(share);
    await f.eventually(
      () =>
        historyEntry
          .querySelector(".temporary-link")
          .textContent.includes("link unavailable"),
      "Scoped link error",
    );
    const proof = proofControls("fixture.txt", { ...f.version, chunkCount: 2 });
    $("versions-dialog").append(proof);
    f.enqueue(
      "GET:/api/objects/proof",
      f.reply({
        verified: true,
        proof: { index: 0, leafCount: 2, siblings: [f.hash] },
        chunkId: f.hash,
        root: f.hash,
      }),
    );
    f.click(proof.querySelector("button"));
    await f.eventually(
      () => proof.textContent.includes("Right sibling"),
      "Proof direction on left leaf",
    );
    proof.remove();
    f.enqueue("POST:/api/objects/restore", f.reply({ version: 4 }));
    const restore = [...historyEntry.querySelectorAll("button")].find(
      (button) => button.textContent === "Restore version",
    );
    f.click(restore);
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("objects-status").textContent.includes("restored as version 4"),
      "Restore success",
    );
    await openVersions("fixture.txt");
    f.click($("new-version"));
    f.verify(
      $("upload-dialog").open && $("expected-version").value === "1",
      "Replacement version action",
    );
    $("upload-dialog").close();
    await f.pause();
    await openVersions("fixture.txt");
    f.enqueue("POST:/api/objects/delete", f.reply({ version: 2 }));
    f.click($("delete-object"));
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("objects-status").textContent.includes("fixture.txt deleted"),
      "Delete success",
    );
    f.enqueue("GET:/api/versions", f.reply(history));
    await openVersions("fixture.txt");
    $("keep-versions").value = 1;
    f.enqueue("POST:/api/objects/prune", f.reply({ removedVersions: 2 }));
    f.click($("prune-versions"));
    f.verify(
      $("confirm-text").textContent.includes("1 retained version"),
      "Singular retention text",
    );
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("objects-status").textContent.includes("2 older versions pruned"),
      "Prune success",
    );
    await f.eventually(
      () =>
        !$("prune-versions").disabled &&
        $("version-subtitle").textContent.includes("1 retained version"),
      "Updated version history",
    );
    $("versions-dialog").close();
    f.enqueue(
      "POST:/api/scrub",
      f.reply({ deferred: false, checkedChunks: 2, repairedReplicas: 1 }),
    );
    f.click($("scrub"));
    await f.eventually(
      () => $("replicas-status").textContent.includes("Scrub checked 2"),
      "Completed manual scrub",
    );
    f.enqueue("POST:/api/garbage-collection", f.reply({ removedReplicas: 1 }));
    f.click($("collect"));
    await f.closeConfirm("confirm");
    await f.eventually(
      () => $("replicas-status").textContent.includes("1 unreferenced replica"),
      "Garbage collection success",
    );
    f.click($("account-toggle"));
    f.verify(
      $("account-toggle").getAttribute("aria-expanded") === "true",
      "Open account menu",
    );
    $("account-toggle").dispatchEvent(
      new PointerEvent("pointerdown", { bubbles: true }),
    );
    f.verify(
      $("account-toggle").getAttribute("aria-expanded") === "true",
      "Pointer inside account menu keeps it open",
    );
    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
    f.verify(
      $("account-toggle").getAttribute("aria-expanded") === "false",
      "Escape closes account menu",
    );
    f.click($("account-toggle"));
    $("main").dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
    f.verify(
      $("account-toggle").getAttribute("aria-expanded") === "false",
      "Pointer outside closes account menu",
    );
  });

  // A 204 login response prevents the browser from replacing the fixture document.
  await page.evaluate(async () => {
    const f = window.fixtures;
    f.enqueue("GET:/api/session", f.reply({}, 401));
    try {
      await api("session");
    } catch (error) {
      f.verify(
        error.message.includes("Session expired"),
        "Expired session handling",
      );
    }
    f.enqueue("GET:/api/download", f.reply({}, 401));
    await downloadObject("fixture.txt", 1, document.createElement("button"));
  });
}

async function main() {
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true });
  try {
    const page = await browser.newPage();
    await page.addInitScript(() => {
      localStorage.setItem("chunkkeel-theme", "invalid-theme");
      window.coverageTicks = [];
      const setIntervalOriginal = window.setInterval;
      window.setInterval = (fn, milliseconds, ...args) => {
        if (milliseconds === 30000) {
          window.coverageTicks.push(fn);
          return 1;
        }
        return setIntervalOriginal(fn, milliseconds, ...args);
      };
    });
    await page.route("**/*", async (route) => {
      const pathname = new URL(route.request().url()).pathname;
      if (pathname === "/console")
        return route.fulfill({ contentType: "text/html", body: html });
      if (pathname === "/assets/console.js")
        return route.fulfill({
          contentType: "application/javascript",
          body: instrumented,
        });
      if (pathname === "/login") return route.fulfill({ status: 204 });
      const key = `${route.request().method()}:${pathname}`;
      if (key in defaults) return route.fulfill({ json: defaults[key] });
      return route.fulfill({
        status: 404,
        body: "Fixture resource unavailable",
      });
    });
    await page.goto(origin + "/console");
    await page.getByText("Connected", { exact: true }).waitFor();
    await exercise(page);
    const coverage = await page.evaluate(() => globalThis.__coverage__);
    assert.ok(coverage?.[sourcePath]);
    fs.writeFileSync(
      path.join(output, "console-fixtures.json"),
      JSON.stringify(coverage),
    );
    const map = createCoverageMap(coverage);
    // Exercise default theme initialization in a new document without saved preferences.
    await page.evaluate(() => localStorage.removeItem("chunkkeel-theme"));
    const second = await browser.newPage();
    await second.route("**/*", async (route) => {
      const pathname = new URL(route.request().url()).pathname;
      if (pathname === "/console")
        return route.fulfill({ contentType: "text/html", body: html });
      if (pathname === "/assets/console.js")
        return route.fulfill({
          contentType: "application/javascript",
          body: instrumented,
        });
      const key = `${route.request().method()}:${pathname}`;
      if (key in defaults) return route.fulfill({ json: defaults[key] });
      return route.fulfill({ status: 404 });
    });
    await second.goto(origin + "/console");
    await second.getByText("Connected", { exact: true }).waitFor();
    assert.equal(await second.locator("#theme").inputValue(), "system");
    map.merge(await second.evaluate(() => globalThis.__coverage__));
    for (const file of process.argv.slice(2))
      map.merge(JSON.parse(fs.readFileSync(file, "utf8")));
    const result = map.getCoverageSummary().toJSON();
    fs.writeFileSync(
      path.join(output, "coverage.json"),
      JSON.stringify(map.toJSON(), null, 2),
    );
    console.log(JSON.stringify(result, null, 2));
    const uncovered = Object.entries(
      map.fileCoverageFor(sourcePath).data.b,
    ).flatMap(([id, counts]) =>
      counts.map((n, i) => (n === 0 ? { id, index: i } : null)).filter(Boolean),
    );
    if (uncovered.length) {
      const file = map.fileCoverageFor(sourcePath).data;
      for (const { id, index } of uncovered)
        console.log(
          `Uncovered branch ${id}.${index} at line ${file.branchMap[id].loc.start.line}`,
        );
      process.exitCode = 1;
    }
  } finally {
    await browser.close();
  }
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
