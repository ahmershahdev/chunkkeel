"use strict";

const $ = (id) => document.getElementById(id);
const csrf = document.querySelector('meta[name="csrf-token"]').content;
const state = {
  page: 0,
  limit: 50,
  listRevision: 0,
  overviewRevision: 0,
  selected: null,
  uploading: false,
  uploadKey: null,
  uploadSession: null,
  membershipEpoch: null,
  online: true,
  pending: new Map(),
};
const dateFormat = new Intl.DateTimeFormat(undefined, {
  dateStyle: "medium",
  timeStyle: "short",
});

function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return "—";
  if (bytes === 0) return "0 B";
  const units = ["B", "KiB", "MiB", "GiB", "TiB"];
  const unit = Math.min(
    Math.floor(Math.log(bytes) / Math.log(1024)),
    units.length - 1,
  );
  return `${new Intl.NumberFormat(undefined, { maximumFractionDigits: unit === 0 ? 0 : 1 }).format(bytes / 1024 ** unit)} ${units[unit]}`;
}

function text(tag, value, className) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  node.textContent = value;
  return node;
}

function button(label, className, handler) {
  const node = text("button", label, className);
  node.type = "button";
  node.addEventListener("click", handler);
  return node;
}

function operationId() {
  if (crypto.randomUUID) return crypto.randomUUID();
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, (value) =>
    value.toString(16).padStart(2, "0"),
  ).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

async function api(path, options = {}) {
  const method = options.method || "GET";
  const headers = { Accept: "application/json", ...options.headers };
  if (method !== "GET") headers["X-CSRF-TOKEN"] = csrf;
  const response = await fetch(`/api/${path}`, {
    ...options,
    method,
    headers,
    cache: "no-store",
    credentials: "same-origin",
    signal: options.signal || AbortSignal.timeout(120000),
  });
  if (response.status === 401) {
    location.assign("/login");
    throw new Error("Session expired. Sign in again.");
  }
  const data = await response.json().catch(() => ({}));
  if (!response.ok)
    throw Object.assign(
      new Error(
        data.message ||
          `Request failed (${response.status}). Refresh and try again.`,
      ),
      { status: response.status },
    );
  return data;
}

function showStatus(message, error = false, area = "status") {
  for (const id of ["status", "objects-status", "replicas-status"]) {
    $(id).textContent = id === area ? message : "";
    $(id).classList.toggle("error", id === area && error);
  }
}

function setConnection(online) {
  state.online = online;
  const indicator = $("connection");
  indicator.classList.toggle("online", online);
  indicator.classList.toggle("offline", !online);
  indicator.replaceChildren(
    document.createElement("i"),
    document.createTextNode(online ? " Connected" : " Disconnected"),
  );
}

function query(params) {
  return new URLSearchParams(params).toString();
}

async function loadOverview() {
  const revision = ++state.overviewRevision;
  $("metrics").setAttribute("aria-busy", "true");
  $("node-cards").setAttribute("aria-busy", "true");
  try {
    const overview = await api("overview");
    if (revision !== state.overviewRevision) return;
    $("object-count").textContent = overview.objects;
    $("logical-bytes").textContent = formatBytes(overview.logicalBytes);
    $("unique-bytes").textContent = formatBytes(overview.uniqueBytes);
    const saved =
      overview.logicalBytes > 0
        ? Math.round(100 * (1 - overview.uniqueBytes / overview.logicalBytes))
        : 0;
    $("dedup-detail").textContent =
      `${overview.uniqueChunks} unique chunks · ${saved}% saved`;
    const online = overview.nodes.filter((node) => node.online).length;
    $("health-count").textContent = `${online}/${overview.nodes.length}`;
    $("health-detail").textContent = overview.degradedChunks
      ? `${overview.degradedChunks} under-replicated chunks`
      : "No under-replicated chunks";
    $("epoch").textContent = `Epoch ${overview.membershipEpoch}`;
    state.membershipEpoch = overview.membershipEpoch;
    $("node-mode").textContent =
      `${overview.nodes.length} ${overview.networked ? "network" : "local"} storage nodes`;
    const used = Math.min(
      100,
      Math.round((100 * overview.logicalBytes) / overview.quotaBytes),
    );
    $("quota-meter").max = overview.quotaBytes;
    $("quota-meter").value = overview.logicalBytes;
    $("quota-detail").textContent =
      `${formatBytes(overview.logicalBytes)} of ${formatBytes(overview.quotaBytes)} retained`;
    $("quota-percent").textContent = `${used}%`;
    $("chunking-mode").textContent =
      overview.chunkingMode === "rolling"
        ? "Rolling · 64–256 KiB"
        : "Fixed · 256 KiB";
    renderScrub(overview.scrub);
    $("physical-bytes").textContent =
      `${formatBytes(overview.physicalBytes)} in referenced replica files · ${overview.degradedChunks} degraded of ${overview.uniqueChunks} unique chunks`;
    renderNodes(overview.nodes);
    void loadDiagnostics(revision);
    setConnection(true);
    $("last-updated").textContent = `Updated ${dateFormat.format(new Date())}`;
  } catch (error) {
    if (revision !== state.overviewRevision) return;
    setConnection(false);
    showStatus(
      error.message || "Could not load overview. Reconnect and refresh.",
      true,
    );
    if (!$("node-cards").querySelector(".node-card"))
      $("node-cards").replaceChildren(
        text(
          "p",
          "Unable to check node health. Refresh to retry.",
          "empty-state",
        ),
      );
  } finally {
    if (revision === state.overviewRevision) {
      $("metrics").setAttribute("aria-busy", "false");
      $("node-cards").setAttribute("aria-busy", "false");
    }
  }
}

function renderScrub(scrub) {
  $("scrub-detail").textContent = scrub.deferred
    ? "Waiting for two available nodes to repair replicas."
    : scrub.inProgress
      ? "A bounded verification sweep is in progress."
      : scrub.lastCompleted
        ? `Last completed ${dateFormat.format(new Date(scrub.lastCompleted))}`
        : "The scheduled scrub has not completed a sweep yet.";
  $("scrub-count").textContent = scrub.lastRun
    ? `${scrub.checkedChunks} checked · ${scrub.repairedReplicas} repaired · ${scrub.unavailableChunks} unavailable`
    : "Awaiting first sweep";
}

async function loadDiagnostics(revision) {
  if (document.body.dataset.role !== "Operator") return;
  $("operator-diagnostics").hidden = false;
  try {
    const [capacities, cache] = await Promise.all([
      api("nodes/capacity"),
      api("nodes/cache"),
    ]);
    if (revision !== state.overviewRevision) return;
    for (const capacity of capacities) {
      const element = document.querySelector(
        `[data-node="${CSS.escape(capacity.id)}"] .disk-capacity`,
      );
      if (element)
        element.textContent = capacity.available
          ? `${formatBytes(capacity.availableBytes)} free`
          : "Unavailable";
    }
    $("cache-detail").textContent =
      `${cache.policy.toUpperCase()} metadata cache · ${cache.capacity} entries · ${cache.hits} hits · ${cache.misses} misses`;
  } catch {
    if (revision === state.overviewRevision)
      $("cache-detail").textContent =
        "Operator telemetry unavailable. Refresh storage data to retry.";
  }
}

function renderNodes(nodes) {
  const cards = nodes.map((node) => {
    const article = document.createElement("article");
    article.className = "node-card";
    article.dataset.node = node.id;
    const header = document.createElement("header");
    header.append(
      text("h3", node.id),
      text(
        "span",
        node.online ? "Online" : "Offline",
        `node-state${node.online ? "" : " inactive"}`,
      ),
    );
    const values = document.createElement("div");
    values.className = "node-values";
    for (const [label, value] of [
      [
        "Verified / expected",
        node.online
          ? `${node.verifiedChunks} / ${node.expectedChunks}`
          : "Unavailable",
      ],
      ["Referenced storage", formatBytes(node.storedBytes)],
      [
        "Missing / excess copies",
        node.online ? `${node.missingChunks} / ${node.excessChunks}` : "—",
      ],
      ["Quarantined", node.quarantinedChunks],
    ]) {
      const row = document.createElement("div");
      row.append(text("span", label), text("b", value));
      values.append(row);
    }
    if (document.body.dataset.role === "Operator") {
      const disk = document.createElement("div");
      disk.append(
        text("span", "Disk capacity"),
        text("b", "Checking…", "disk-capacity"),
      );
      values.append(disk);
    }
    article.append(header, values);
    if (node.online && node.expectedChunks > 0) {
      const meter = document.createElement("meter");
      meter.className = "node-health-bar";
      meter.min = 0;
      meter.max = node.expectedChunks;
      meter.value = node.expectedChunks - node.missingChunks;
      meter.setAttribute("aria-label", `${node.id} expected replicas verified`);
      article.append(meter);
    }
    if (node.online) {
      const integrity = document.createElement("details");
      integrity.className = "node-fingerprints";
      integrity.append(
        text(
          "summary",
          node.expectedRoot === node.verifiedRoot
            ? "Merkle roots match"
            : "Placement fingerprints differ",
        ),
      );
      const hashes = document.createElement("dl");
      hashes.append(
        text("dt", "Expected placement"),
        text("dd", node.expectedRoot),
        text("dt", "Verified replicas"),
        text("dd", node.verifiedRoot),
      );
      integrity.append(hashes);
      article.append(integrity);
    }
    if (document.body.dataset.role === "Operator") {
      const nodeControl = button(
        node.online ? "Take offline" : "Bring online",
        "button secondary",
        async (event) => {
          const control = event.currentTarget;
          if (
            !(await confirmAction(
              node.online ? "Take node offline?" : "Bring node online?",
              node.online
                ? `${node.id} will be excluded from reads and new placement. Existing data remains on disk.`
                : `${node.id} will become available for reads and placement.`,
              node.online ? "Take offline" : "Bring online",
            ))
          )
            return;
          control.disabled = true;
          try {
            await api(
              `nodes/${encodeURIComponent(node.id)}?${query({ online: !node.online, epoch: state.membershipEpoch })}`,
              { method: "POST" },
            );
            showStatus(
              `${node.id} is now ${node.online ? "offline" : "online"}.`,
              false,
              "replicas-status",
            );
            await loadOverview();
          } catch (error) {
            showStatus(error.message, true, "replicas-status");
            if (error.status === 409) await loadOverview();
          } finally {
            control.disabled = false;
          }
        },
      );
      nodeControl.setAttribute(
        "aria-label",
        node.online ? `Take offline ${node.id}` : `Bring online ${node.id}`,
      );
      article.append(nodeControl);
    }
    return article;
  });
  $("node-cards").dataset.layout = nodes.length === 3 ? "three" : "many";
  $("node-cards").replaceChildren(...cards);
}

async function loadObjects() {
  const revision = ++state.listRevision;
  const rows = $("object-rows");
  rows.setAttribute("aria-busy", "true");
  $("previous").disabled = true;
  $("next").disabled = true;
  try {
    const result = await api(
      `objects?${query({ query: $("search").value, includeDeleted: $("include-deleted").checked, page: state.page, limit: state.limit })}`,
    );
    if (revision !== state.listRevision) return;
    if (result.total > 0 && !result.items.length && state.page > 0) {
      state.page = Math.max(0, Math.ceil(result.total / state.limit) - 1);
      return loadObjects();
    }
    rows.replaceChildren();
    if (result.items.length === 0) {
      const message = $("search").value
        ? "No objects match your search."
        : "No objects yet. Upload your first file to get started.";
      emptyRow(rows, message);
    } else {
      for (const object of result.items) rows.append(objectRow(object));
    }
    $("table-summary").textContent = result.total
      ? `${state.page * state.limit + 1}–${state.page * state.limit + result.items.length} of ${result.total} objects`
      : "0 objects";
    $("previous").disabled = state.page === 0;
    $("next").disabled = (state.page + 1) * state.limit >= result.total;
  } catch (error) {
    if (revision !== state.listRevision) return;
    rows.replaceChildren();
    emptyRow(rows, "Could not load objects. Refresh to try again.");
    $("table-summary").textContent = "Unavailable";
    showStatus(error.message, true, "objects-status");
  } finally {
    if (revision === state.listRevision)
      rows.setAttribute("aria-busy", "false");
  }
}

function emptyRow(rows, message) {
  const row = document.createElement("tr");
  const cell = text("td", message, "empty-state");
  cell.colSpan = 5;
  row.append(cell);
  rows.append(row);
}

function objectRow(object) {
  const row = document.createElement("tr");
  const name = document.createElement("td");
  const label = document.createElement("div");
  label.className = "object-name";
  const icon = text("span", "▤", "object-icon");
  icon.setAttribute("aria-hidden", "true");
  const details = text("span", object.name);
  if (object.deleted) details.append(text("span", "Deleted", "deleted-tag"));
  label.append(icon, details);
  name.append(label);
  const version = document.createElement("td");
  version.append(text("span", `v${object.version}`, "version-pill"));
  const action = document.createElement("td");
  const control = button("Versions", "row-button", () =>
    openVersions(object.name),
  );
  control.setAttribute("aria-label", `View versions of ${object.name}`);
  action.append(control);
  if (!object.deleted) {
    const download = button("Download", "row-button", (event) =>
      downloadObject(object.name, object.version, event.currentTarget),
    );
    download.setAttribute("aria-label", `Download ${object.name}`);
    action.append(document.createTextNode(" "), download);
  }
  row.append(
    name,
    text("td", object.deleted ? "—" : formatBytes(object.size)),
    version,
    text("td", dateFormat.format(new Date(object.created))),
    action,
  );
  return row;
}

async function refresh() {
  $("refresh").disabled = true;
  try {
    await Promise.all([loadOverview(), loadObjects()]);
  } finally {
    $("refresh").disabled = false;
  }
}

function openUpload(name = "", version = 0) {
  $("upload-form").reset();
  $("object-name").value = name;
  $("object-name").readOnly = version > 0;
  $("name-hint").hidden = version > 0;
  $("expected-version").value = version;
  $("upload-title").textContent = version
    ? "Upload new version"
    : "Upload object";
  $("upload-submit").textContent = version ? "Upload version" : "Upload object";
  $("upload-context").textContent = version
    ? `Create a new immutable version of ${name}.`
    : "Create a new object in your namespace.";
  $("upload-error").textContent = "";
  $("upload-progress").hidden = true;
  $("upload-progress-text").hidden = true;
  $("version-context").textContent = version
    ? `This will create version ${version + 1}. Version ${version} will be retained.`
    : "Your object will start at version 1.";
  state.uploadKey = operationId();
  $("upload-dialog").showModal();
  $("file").focus();
}

async function uploadFile(formData, file) {
  if (!crypto.subtle)
    throw new Error(
      "Open Chunkkeel over HTTPS or localhost to verify uploads.",
    );
  const digest = new Uint8Array(
    await crypto.subtle.digest("SHA-256", await file.arrayBuffer()),
  );
  const sha256 = Array.from(digest, (value) =>
    value.toString(16).padStart(2, "0"),
  ).join("");
  let status = await api(
    `uploads?${query({ name: formData.get("name"), expected: formData.get("expected"), operation: state.uploadKey, size: file.size, sha256 })}`,
    { method: "POST" },
  );
  state.uploadSession = status.id;
  $("upload-submit").textContent = "Uploading…";
  updateUploadProgress(status.offset, file.size);
  while (status.offset < file.size) {
    const previous = status.offset;
    const part = file.slice(previous, previous + status.partBytes);
    status = await api(`uploads/${status.id}?offset=${previous}`, {
      method: "PUT",
      headers: { "Content-Type": "application/octet-stream" },
      body: part,
    });
    if (status.offset <= previous)
      throw new Error("Upload offset did not advance. Retry to resume.");
    updateUploadProgress(status.offset, file.size);
  }
  $("upload-submit").textContent = "Verifying…";
  $("upload-progress-text").textContent =
    "Checking the stored checksum and committing replicas…";
  const manifest = await api(`uploads/${status.id}/complete`, {
    method: "POST",
  });
  state.uploadSession = null;
  return manifest;
}

function updateUploadProgress(offset, size) {
  const percent = size === 0 ? 100 : Math.round((100 * offset) / size);
  $("upload-progress").value = percent;
  $("upload-progress-text").textContent =
    `${formatBytes(offset)} of ${formatBytes(size)} uploaded · ${percent}%`;
}

function cancelUploadSession() {
  const session = state.uploadSession;
  state.uploadSession = null;
  if (session) api(`uploads/${session}`, { method: "DELETE" }).catch(() => {});
}

$("upload-form").addEventListener("input", () => {
  if (!state.uploading) {
    cancelUploadSession();
    state.uploadKey = operationId();
  }
});
$("file").addEventListener("change", () => {
  if (!$("object-name").value && $("file").files.length)
    $("object-name").value = $("file").files[0].name;
});
$("upload-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (state.uploading) return;
  const file = $("file").files[0];
  if (!file || file.size > 64 * 1024 * 1024) {
    $("upload-error").textContent = "Choose a file of 64 MiB or less.";
    return;
  }
  const formData = new FormData(event.currentTarget);
  formData.set("operation", state.uploadKey);
  formData.set("name", $("object-name").value);
  state.uploading = true;
  $("upload-error").textContent = "";
  $("upload-submit").textContent = "Preparing…";
  $("upload-progress").hidden = false;
  $("upload-progress").value = 0;
  $("upload-progress-text").hidden = false;
  $("upload-progress-text").textContent = "Preparing file checksum…";
  const controls = Array.from(
    $("upload-form").querySelectorAll("input, button"),
  );
  controls.forEach((control) => (control.disabled = true));
  try {
    const manifest = await uploadFile(formData, file);
    $("upload-dialog").close();
    showStatus(
      `${formData.get("name")} uploaded as version ${manifest.version}.`,
      false,
      "objects-status",
    );
    state.page = 0;
    $("search").value = "";
    await refresh();
  } catch (error) {
    $("upload-error").textContent =
      error.status === 409 && formData.get("expected") === "0"
        ? `${error.message} If the object exists, open Versions to replace it.`
        : `${error.message} Retry to resume this upload.`;
  } finally {
    state.uploading = false;
    controls.forEach((control) => (control.disabled = false));
    $("upload-submit").textContent =
      Number($("expected-version").value) > 0
        ? "Upload version"
        : "Upload object";
  }
});
$("upload-dialog").addEventListener("cancel", (event) => {
  if (state.uploading) event.preventDefault();
});
$("upload-dialog").addEventListener("close", () => {
  if (!state.uploading) cancelUploadSession();
});

async function openVersions(name) {
  const dialog = $("versions-dialog");
  if (!dialog.open) dialog.showModal();
  dialog.scrollTop = 0;
  state.selected = { name, current: null };
  $("version-title").textContent = name;
  $("version-subtitle").textContent = "Loading version history…";
  $("version-error").textContent = "";
  $("version-status").textContent = "";
  $("version-items").replaceChildren();
  dialog.querySelector('[data-close="versions-dialog"]').disabled = false;
  $("prune-versions").disabled = false;
  $("delete-object").disabled = true;
  $("new-version").disabled = true;
  $("retention-controls").hidden = true;
  const selection = state.selected;
  try {
    const history = await api(`versions?${query({ name, summary: true })}`);
    if (selection !== state.selected || !dialog.open) return;
    selection.current = history[0];
    $("version-subtitle").textContent =
      `${history.length} retained ${history.length === 1 ? "version" : "versions"}`;
    $("version-items").replaceChildren(
      ...history.map((version) =>
        versionEntry(name, version, selection.current.version),
      ),
    );
    $("delete-object").disabled = selection.current.deleted;
    $("new-version").disabled = false;
    $("keep-versions").max = Math.max(1, history.length - 1);
    $("keep-versions").value = 1;
    $("retention-controls").hidden = history.length < 2;
  } catch (error) {
    if (selection === state.selected)
      $("version-error").textContent = error.message;
  }
}

function versionEntry(name, version, current) {
  const card = document.createElement("article");
  card.className = "version-entry";
  const header = document.createElement("header");
  header.append(
    text(
      "strong",
      `Version ${version.version}${version.deleted ? " · Deleted" : ""}${version.version === current ? " · Current" : ""}`,
    ),
    text("small", dateFormat.format(new Date(version.created))),
  );
  card.append(header);
  if (!version.deleted) {
    const details = document.createElement("dl");
    for (const [label, value] of [
      ["Size", formatBytes(version.size)],
      ["Chunks", version.chunkCount],
    ]) {
      details.append(text("dt", label), text("dd", value));
    }
    if (version.restoredFrom)
      details.append(
        text("dt", "Restored from"),
        text("dd", `v${version.restoredFrom}`),
      );
    const actions = document.createElement("div");
    actions.className = "action-group";
    actions.append(
      button("Download", "button secondary", (event) =>
        downloadObject(name, version.version, event.currentTarget),
      ),
    );
    const linkPanel = document.createElement("div");
    linkPanel.className = "temporary-link";
    linkPanel.hidden = true;
    const linkStatus = text("p", "", "field-hint");
    linkStatus.setAttribute("role", "status");
    const linkInput = document.createElement("input");
    linkInput.readOnly = true;
    linkInput.setAttribute(
      "aria-label",
      `Temporary download link for version ${version.version}`,
    );
    linkInput.hidden = true;
    const share = button("Temporary link", "button secondary", async () => {
      share.disabled = true;
      linkPanel.hidden = false;
      linkInput.hidden = true;
      linkStatus.textContent = "Creating link…";
      try {
        const link = await api(
          `download-link?${query({ name, version: version.version })}`,
          { method: "POST" },
        );
        linkInput.value = new URL(link.url, location.origin).href;
        linkInput.hidden = false;
        linkStatus.textContent = `Anyone with this link can download this version until ${dateFormat.format(new Date(link.expires))}.`;
        linkInput.focus();
        linkInput.select();
      } catch (error) {
        linkStatus.textContent = error.message;
      } finally {
        share.disabled = false;
      }
    });
    linkPanel.append(linkStatus, linkInput);
    actions.append(share);
    if (version.version !== current)
      actions.append(
        button("Restore version", "button secondary", () =>
          changeVersion("restore", name, current, version.version),
        ),
      );
    const integrity = document.createElement("details");
    integrity.className = "version-integrity";
    integrity.append(text("summary", "Integrity details"));
    const fingerprints = document.createElement("dl");
    fingerprints.append(
      text("dt", "SHA-256"),
      text("dd", version.sha256),
      text("dt", "Merkle root"),
      text("dd", version.merkleRoot),
    );
    integrity.append(fingerprints);
    if (version.chunkCount > 0) integrity.append(proofControls(name, version));
    card.append(details, integrity, actions, linkPanel);
  }
  return card;
}

function proofControls(name, version) {
  const section = document.createElement("div");
  const controls = document.createElement("div");
  controls.className = "proof-controls";
  const label = text("label", "Chunk number");
  const input = document.createElement("input");
  input.type = "number";
  input.min = 1;
  input.max = version.chunkCount;
  input.value = 1;
  input.required = true;
  label.append(input);
  const result = document.createElement("div");
  result.className = "proof-result";
  result.setAttribute("role", "status");
  result.hidden = true;
  const verify = button(
    "Inspect Merkle proof",
    "button secondary",
    async () => {
      if (!input.reportValidity()) return;
      verify.disabled = true;
      result.hidden = false;
      result.textContent = "Building proof…";
      try {
        const data = await api(
          `objects/proof?${query({ name, version: version.version, chunk: Number(input.value) - 1 })}`,
        );
        result.replaceChildren(
          text(
            "strong",
            data.verified
              ? "Proof verified against manifest root"
              : "Proof verification failed",
          ),
          text("p", `Chunk ${data.proof.index + 1} of ${data.proof.leafCount}`),
          text("code", data.chunkId),
        );
        if (data.proof.siblings.length) {
          const list = document.createElement("ol");
          let position = data.proof.index;
          for (const sibling of data.proof.siblings) {
            const item = text(
              "li",
              `${position % 2 === 0 ? "Right" : "Left"} sibling`,
            );
            item.append(text("code", sibling));
            list.append(item);
            position = Math.floor(position / 2);
          }
          result.append(list);
        }
        result.append(text("p", "Manifest root"), text("code", data.root));
      } catch (error) {
        result.textContent = error.message;
      } finally {
        verify.disabled = false;
      }
    },
  );
  controls.append(label, verify);
  section.append(controls, result);
  return section;
}

async function downloadObject(name, version, control) {
  control.disabled = true;
  try {
    const response = await fetch(`/api/download?${query({ name, version })}`, {
      credentials: "same-origin",
      cache: "no-store",
      signal: AbortSignal.timeout(120000),
    });
    if (response.status === 401) location.assign("/login");
    if (!response.ok) {
      const data = await response.json().catch(() => ({}));
      throw new Error(
        data.message ||
          `Download failed (${response.status}). Check replica health.`,
      );
    }
    const url = URL.createObjectURL(await response.blob());
    const link = document.createElement("a");
    link.href = url;
    link.download = name;
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 30000);
    if ($("versions-dialog").open)
      $("version-status").textContent =
        `${name} version ${version} downloaded.`;
    else
      showStatus(
        `${name} version ${version} downloaded.`,
        false,
        "objects-status",
      );
  } catch (error) {
    if ($("versions-dialog").open)
      $("version-error").textContent = error.message;
    else showStatus(error.message, true, "objects-status");
  } finally {
    control.disabled = false;
  }
}

function confirmAction(title, message, label) {
  const dialog = $("confirm-dialog");
  $("confirm-title").textContent = title;
  $("confirm-text").textContent = message;
  $("confirm-action").textContent = label;
  dialog.returnValue = "cancel";
  return new Promise((resolve) => {
    dialog.addEventListener(
      "close",
      () => resolve(dialog.returnValue === "confirm"),
      { once: true },
    );
    dialog.showModal();
  });
}

async function changeVersion(action, name, expected, version) {
  const isDelete = action === "delete";
  if (
    !(await confirmAction(
      isDelete ? "Delete object?" : "Restore this version?",
      isDelete
        ? `${name} will be hidden from the active listing. All previous versions remain available.`
        : `Version ${version} of ${name} will become a new current version.`,
      isDelete ? "Delete object" : "Restore version",
    ))
  )
    return;
  const signature = JSON.stringify([action, name, expected, version]);
  const operation = state.pending.get(signature) || operationId();
  state.pending.set(signature, operation);
  const params = { name, expected, operation };
  if (!isDelete) params.version = version;
  const controls = Array.from($("versions-dialog").querySelectorAll("button"));
  controls.forEach((control) => (control.disabled = true));
  try {
    const manifest = await api(`objects/${action}?${query(params)}`, {
      method: "POST",
    });
    state.pending.delete(signature);
    $("versions-dialog").close();
    showStatus(
      `${name} ${isDelete ? "deleted" : `restored as version ${manifest.version}`}.`,
      false,
      "objects-status",
    );
    await refresh();
  } catch (error) {
    $("version-error").textContent = error.message;
  } finally {
    controls.forEach((control) => (control.disabled = false));
    $("delete-object").disabled =
      !state.selected?.current || state.selected.current.deleted;
    $("new-version").disabled = !state.selected?.current;
  }
}

async function maintenance(path, control, resultMessage) {
  control.disabled = true;
  try {
    const result = await api(path, { method: "POST" });
    showStatus(resultMessage(result), false, "replicas-status");
    await loadOverview();
  } catch (error) {
    showStatus(error.message, true, "replicas-status");
  } finally {
    control.disabled = false;
  }
}

document
  .querySelectorAll("[data-close]")
  .forEach((control) =>
    control.addEventListener("click", () => $(control.dataset.close).close()),
  );
$("upload-open").addEventListener("click", () => openUpload());
$("refresh").addEventListener("click", () => {
  showStatus("");
  void refresh();
});
$("previous").addEventListener("click", () => {
  state.page--;
  void loadObjects();
});
$("next").addEventListener("click", () => {
  state.page++;
  void loadObjects();
});
let searchTimer;
$("search").addEventListener("input", () => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    state.page = 0;
    void loadObjects();
  }, 260);
});
$("include-deleted").addEventListener("change", () => {
  state.page = 0;
  void loadObjects();
});
$("new-version").addEventListener("click", () => {
  if (!state.selected?.current) return;
  $("versions-dialog").close();
  openUpload(state.selected.name, state.selected.current.version);
});
$("delete-object").addEventListener("click", () => {
  if (state.selected?.current)
    void changeVersion(
      "delete",
      state.selected.name,
      state.selected.current.version,
    );
});
$("prune-versions").addEventListener("click", async (event) => {
  const selection = state.selected;
  const control = event.currentTarget;
  const keep = Number($("keep-versions").value);
  if (
    !selection?.current ||
    !Number.isInteger(keep) ||
    !$("keep-versions").reportValidity()
  )
    return;
  if (
    !(await confirmAction(
      "Prune older versions?",
      `Only the latest ${keep} retained ${keep === 1 ? "version" : "versions"} of ${selection.name} will remain. Pruned versions cannot be restored.`,
      "Prune history",
    ))
  )
    return;
  control.disabled = true;
  try {
    const result = await api(
      `objects/prune?${query({ name: selection.name, expected: selection.current.version, keep })}`,
      { method: "POST" },
    );
    showStatus(
      `${result.removedVersions} older versions pruned. Collect garbage to reclaim unreferenced replicas.`,
      false,
      "objects-status",
    );
    await openVersions(selection.name);
    await refresh();
  } catch (error) {
    $("version-error").textContent = error.message;
  } finally {
    control.disabled = false;
  }
});
$("repair").addEventListener("click", (event) =>
  maintenance(
    "repair",
    event.currentTarget,
    (result) =>
      `Repair complete. ${result.repairedReplicas} replicas repaired, ${result.relocatedReplicas} excess copies relocated, ${result.unavailableChunks} chunks unavailable.`,
  ),
);
$("scrub").addEventListener("click", (event) =>
  maintenance("scrub?batch=32", event.currentTarget, (result) =>
    result.deferred
      ? "Scrub deferred until two nodes are available."
      : `Scrub checked ${result.checkedChunks} chunks in this sweep; ${result.repairedReplicas} replicas repaired.`,
  ),
);
$("collect").addEventListener("click", async (event) => {
  const control = event.currentTarget;
  if (
    await confirmAction(
      "Collect unreferenced replicas?",
      "Garbage collection removes orphaned chunk copies. All retained versions remain available.",
      "Collect garbage",
    )
  ) {
    await maintenance(
      "garbage-collection",
      control,
      (result) =>
        `${result.removedReplicas} unreferenced replica files removed.`,
    );
  }
});

const theme = $("theme");
const accountToggle = $("account-toggle");
const sidebar = document.querySelector(".sidebar");
function setAccountOpen(open) {
  sidebar.classList.toggle("account-open", open);
  accountToggle.setAttribute("aria-expanded", String(open));
}
accountToggle.addEventListener("click", () =>
  setAccountOpen(!sidebar.classList.contains("account-open")),
);
document.addEventListener("pointerdown", (event) => {
  if (!sidebar.contains(event.target)) setAccountOpen(false);
});
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && sidebar.classList.contains("account-open")) {
    setAccountOpen(false);
    accountToggle.focus();
  }
});
try {
  theme.value = localStorage.getItem("chunkkeel-theme") || "system";
} catch {
  theme.value = "system";
}
if (!["light", "dark", "system"].includes(theme.value)) theme.value = "system";
document.body.dataset.theme = theme.value;
theme.addEventListener("change", () => {
  document.body.dataset.theme = theme.value;
  try {
    localStorage.setItem("chunkkeel-theme", theme.value);
  } catch {
    /* Storage may be disabled. */
  }
});
document.querySelectorAll('.side-nav a[href^="#"]').forEach((link) =>
  link.addEventListener("click", () => {
    setAccountOpen(false);
    document
      .querySelectorAll(".side-nav a[aria-current]")
      .forEach((item) => item.removeAttribute("aria-current"));
    link.setAttribute("aria-current", "location");
  }),
);
window.addEventListener("offline", () => {
  setConnection(false);
  showStatus(
    "Connection lost. Reconnect and refresh before changing objects.",
    true,
  );
});
window.addEventListener("online", () => {
  showStatus("Connection restored. Refreshing storage data.");
  void refresh();
});
setInterval(async () => {
  if (document.hidden || !state.online || state.uploading) return;
  try {
    renderScrub(await api("scrub"));
  } catch {
    /* Refresh remains available for transient errors. */
  }
}, 30000);
void refresh();
