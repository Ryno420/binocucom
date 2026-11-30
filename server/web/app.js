// Binocucom web page. Same API as the phone (server/API.md), signed in with the HttpOnly cookie.
// Rules: every request that changes something sends X-Binocucom: web; server text goes in with
// textContent only; no inline script or style anywhere (strict CSP).
"use strict";

const PAGE_VERSION = "1.1";
const WEB = { "X-Binocucom": "web" };
const ALLOWED_EXT = ["png", "jpg", "jpeg", "webp", "gif", "m4a", "mp4", "pdf", "txt", "zip"];
const MAX_FILES = 10;
const MAX_TOTAL = 99 * 1024 * 1024; // the server's limit is 100 MB for the whole request
const MAX_TEXT = 100000;
const TAG_RE = /^[a-z0-9-]{1,24}$/;
const VIEWS = ["drop", "builds", "activity", "settings"];
const PROJECT_KEY = "binocucom.project";

const $ = (id) => document.getElementById(id);

const app = {
  signedIn: false,
  health: null,
  projects: [],
  project: null,
  type: "note",
  files: [], // {file, url?}
  draftId: null,
  created: null,
  sending: false,
};

// ---- helpers -----------------------------------------------------------------------------------

function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (value === undefined || value === null || value === false) continue;
    if (key === "class") node.className = value;
    else if (key === "text") node.textContent = value;
    else if (key.startsWith("on")) node.addEventListener(key.slice(2), value);
    else node.setAttribute(key, value === true ? "" : value);
  }
  for (const child of children) {
    if (child === null || child === undefined || child === false) continue;
    node.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return node;
}

function show(node, visible) { node.hidden = !visible; }

function setError(id, message) {
  const node = $(id);
  node.textContent = message || "";
  show(node, Boolean(message));
}

let toastTimer = null;
function toast(message, bad = false) {
  const node = $("toast");
  node.textContent = message;
  node.classList.toggle("bad", bad);
  show(node, true);
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => show(node, false), bad ? 6000 : 3500);
}

function storage(key, value) {
  try {
    if (value === undefined) return localStorage.getItem(key);
    localStorage.setItem(key, value);
  } catch { /* private window or blocked: fine without it */ }
  return null;
}

function formatSize(bytes) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(bytes < 10 * 1024 * 1024 ? 1 : 0)} MB`;
}

function timeAgo(iso) {
  const then = new Date(iso);
  if (Number.isNaN(then.getTime())) return "";
  const seconds = Math.round((Date.now() - then.getTime()) / 1000);
  if (seconds < 60) return "just now";
  if (seconds < 3600) return `${Math.floor(seconds / 60)} min ago`;
  if (seconds < 86400) return `${Math.floor(seconds / 3600)} h ago`;
  if (seconds < 172800) return "yesterday";
  return then.toLocaleDateString(undefined, { month: "short", day: "numeric",
    year: then.getFullYear() === new Date().getFullYear() ? undefined : "numeric" });
}

function isoWithOffset(date) {
  const pad = (n) => String(Math.floor(Math.abs(n))).padStart(2, "0");
  const offset = -date.getTimezoneOffset();
  const sign = offset >= 0 ? "+" : "-";
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}` +
    `${sign}${pad(offset / 60)}:${pad(offset % 60)}`;
}

function extensionOf(name) {
  const dot = name.lastIndexOf(".");
  return dot < 0 ? "" : name.slice(dot + 1).toLowerCase();
}

async function errorMessage(response, fallback) {
  try {
    const detail = (await response.json()).detail;
    if (detail && typeof detail.message === "string") return detail.message;
  } catch { /* not JSON */ }
  return fallback;
}

/** fetch with the cookie; non-GET adds the web header. A 401 sends you back to sign-in. */
async function api(path, options = {}) {
  const method = options.method || "GET";
  const headers = { ...(options.headers || {}), ...(method === "GET" ? {} : WEB) };
  const response = await fetch(path, { ...options, method, headers, credentials: "same-origin" });
  if (response.status === 401 && app.signedIn) signedOut("Signed out. Sign in again.");
  return response;
}

function setDot(state) {
  const dot = $("status-dot");
  dot.classList.toggle("online", state === "online");
  dot.classList.toggle("offline", state === "offline");
  dot.parentElement.title = state === "online" ? "Connected to the PC" : state === "offline" ? "Can't reach the PC" : "";
}

// ---- views ---------------------------------------------------------------------------------------

function currentView() {
  const name = location.hash.replace("#", "");
  return VIEWS.includes(name) ? name : "drop";
}

function route() {
  show($("booting"), false);
  if (!app.signedIn) {
    for (const v of VIEWS) show($(`view-${v}`), false);
    show($("tabs"), false);
    show($("view-signin"), true);
    return;
  }
  show($("view-signin"), false);
  show($("tabs"), true);
  const view = currentView();
  for (const v of VIEWS) show($(`view-${v}`), v === view);
  for (const link of $("tabs").querySelectorAll("a")) {
    if (link.dataset.view === view) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  }
  document.title = view === "drop" ? "Binocucom" : `${view[0].toUpperCase()}${view.slice(1)} - Binocucom`;
  if (view === "builds") loadBuilds();
  if (view === "activity") loadActivity();
  if (view === "settings") renderSettings();
  // Not on phones: the keyboard would pop up on every tab switch.
  if (view === "drop" && window.matchMedia("(min-width: 641px)").matches) $("drop-text").focus({ preventScroll: true });
}

// ---- boot + sign in --------------------------------------------------------------------------------

async function boot() {
  let info = null;
  try {
    const response = await fetch("/health", { credentials: "same-origin" });
    info = response.ok ? await response.json() : null;
    setDot(response.ok || response.status === 401 ? "online" : "offline");
  } catch {
    setDot("offline");
  }
  if (info && info.version) {
    await signedIn(info);
  } else {
    app.signedIn = false;
    route();
  }
}

async function signedIn(info) {
  app.signedIn = true;
  app.health = info;
  stopPairing();
  await loadProjects();
  route();
}

function signedOut(message) {
  app.signedIn = false;
  stopPairing();
  showPairStart();
  route();
  if (message) toast(message, true);
}

async function refreshHealth() {
  try {
    const response = await api("/health");
    if (response.ok) {
      app.health = await response.json();
      setDot("online");
    } else {
      setDot("offline");
    }
  } catch {
    setDot("offline");
  }
}

let pairTimer = null;

function stopPairing() {
  clearInterval(pairTimer);
  pairTimer = null;
}

function showPairStart() {
  show($("pair-start"), true);
  show($("pair-waiting"), false);
}

async function startPairing() {
  setError("pair-error", "");
  let response;
  try {
    response = await fetch("/web/pair/start", { method: "POST", headers: WEB, credentials: "same-origin" });
  } catch {
    return setError("pair-error", "Can't reach the PC. Check that Tailscale is on.");
  }
  if (!response.ok) return setError("pair-error", await errorMessage(response, "Couldn't get a sign-in code."));
  const { code } = await response.json();
  $("pair-code").textContent = code;
  $("pair-qr").src = `/web/pair/qr.svg?t=${Date.now()}`;
  show($("pair-start"), false);
  show($("pair-waiting"), true);
  stopPairing();
  pairTimer = setInterval(pollPairing, 2000);
}

async function pollPairing() {
  let status;
  try {
    const response = await fetch("/web/pair/poll", { method: "POST", headers: WEB, credentials: "same-origin" });
    status = (await response.json()).status;
  } catch {
    return; // a blip: try again on the next tick
  }
  if (status === "approved") {
    stopPairing();
    const response = await fetch("/health", { credentials: "same-origin" });
    await signedIn(await response.json());
    toast("Signed in.");
  } else if (status === "expired") {
    stopPairing();
    showPairStart();
    setError("pair-error", "That code ran out. Show a new one.");
  }
}

async function signInWithToken(event) {
  event.preventDefault();
  setError("token-error", "");
  const token = $("token").value;
  $("token").value = "";
  let response;
  try {
    response = await fetch("/web/login", {
      method: "POST",
      credentials: "same-origin",
      headers: { ...WEB, "Content-Type": "application/json" },
      body: JSON.stringify({ token }),
    });
  } catch {
    return setError("token-error", "Can't reach the PC. Check that Tailscale is on.");
  }
  if (response.status !== 204) return setError("token-error", await errorMessage(response, "Sign-in failed."));
  const health = await fetch("/health", { credentials: "same-origin" });
  await signedIn(await health.json());
}

async function signOut() {
  try { await api("/web/logout", { method: "POST" }); } catch { /* the cookie dies with the page anyway */ }
  signedOut();
  toast("Signed out of this browser.");
}

// ---- projects ------------------------------------------------------------------------------------

async function loadProjects() {
  try {
    const response = await api("/projects");
    if (!response.ok) return;
    app.projects = (await response.json()).projects;
  } catch {
    setDot("offline");
    return;
  }
  const saved = storage(PROJECT_KEY);
  const usable = app.projects.filter((p) => p.available);
  const keep = app.projects.find((p) => p.id === (app.project || saved) && p.available);
  app.project = keep ? keep.id : (usable[0] ? usable[0].id : null);
  renderProjectPills();
  renderActivityFilter();
}

function renderProjectPills() {
  const box = $("project-pills");
  box.replaceChildren();
  if (!app.projects.length) {
    box.append(el("p", { class: "muted", text: "No projects on the PC. Add one to server/projects.json." }));
    return;
  }
  for (const p of app.projects) {
    box.append(el("button", {
      type: "button",
      class: "pill",
      "aria-pressed": String(p.id === app.project),
      disabled: !p.available,
      title: p.available ? (p.default_usage === "reference-only" ? "Drops here are reference only" : null)
        : "This project's folder isn't available on the PC right now",
      onclick: () => {
        app.project = p.id;
        storage(PROJECT_KEY, p.id);
        renderProjectPills();
      },
    }, p.available ? p.name : `${p.name} (offline)`));
  }
}

// ---- drop ----------------------------------------------------------------------------------------

function newDraft() {
  app.draftId = crypto.randomUUID();
  app.created = null;
}

function touchDraft() {
  if (!app.created) app.created = new Date();
}

function setType(type) {
  app.type = type;
  for (const pill of $("type-pills").querySelectorAll(".pill")) {
    pill.setAttribute("aria-pressed", String(pill.dataset.type === type));
  }
}

function parseTags() {
  const raw = $("drop-tags").value.trim().toLowerCase();
  if (!raw) return { tags: [] };
  const tags = [...new Set(raw.split(/[\s,]+/).filter(Boolean).map((t) => t.replace(/^#/, "")))];
  const bad = tags.filter((t) => !TAG_RE.test(t));
  if (bad.length) return { error: `Tags can only use a-z, 0-9 and "-" (up to 24 each): ${bad.join(", ")}` };
  if (tags.length > 10) return { error: "Up to 10 tags." };
  return { tags };
}

function addFiles(list) {
  touchDraft();
  setError("drop-error", "");
  const rejected = [];
  for (const file of list) {
    if (!ALLOWED_EXT.includes(extensionOf(file.name))) { rejected.push(file.name); continue; }
    if (app.files.length >= MAX_FILES) { toast(`Up to ${MAX_FILES} files per drop.`, true); break; }
    const isImage = file.type.startsWith("image/");
    app.files.push({ file, url: isImage ? URL.createObjectURL(file) : null });
  }
  if (rejected.length) toast(`Can't send ${rejected.join(", ")}. Allowed: ${ALLOWED_EXT.join(" ")}`, true);
  renderFiles();
}

function removeFile(index) {
  const [gone] = app.files.splice(index, 1);
  if (gone && gone.url) URL.revokeObjectURL(gone.url);
  renderFiles();
}

function totalSize() {
  return app.files.reduce((sum, f) => sum + f.file.size, 0);
}

function renderFiles() {
  const list = $("file-list");
  list.replaceChildren();
  app.files.forEach((entry, index) => {
    list.append(el("li", {},
      entry.url ? el("img", { class: "thumb", src: entry.url, alt: "" }) : null,
      el("span", { class: "name", title: entry.file.name, text: entry.file.name }),
      el("span", { class: "muted small", text: formatSize(entry.file.size) }),
      el("button", { type: "button", class: "btn ghost", "aria-label": `Remove ${entry.file.name}`,
        onclick: () => removeFile(index) }, "Remove"),
    ));
  });
  if (totalSize() > MAX_TOTAL) {
    list.append(el("li", {}, el("span", { class: "bad", text: `Over 100 MB (${formatSize(totalSize())}). Remove something.` })));
  }
  const hasAudio = app.files.some((f) => extensionOf(f.file.name) === "m4a");
  show($("transcribe-row"), hasAudio);
  if (!hasAudio) $("drop-transcribe").checked = false;
}

function clearDraft() {
  $("drop-text").value = "";
  $("drop-tags").value = "";
  setError("tags-error", "");
  setError("drop-error", "");
  for (const f of app.files) if (f.url) URL.revokeObjectURL(f.url);
  app.files = [];
  renderFiles();
  setType("note");
  newDraft();
}

async function sendDrop(event) {
  if (event) event.preventDefault();
  if (app.sending) return;
  setError("drop-error", "");
  const text = $("drop-text").value;
  const tagResult = parseTags();
  setError("tags-error", tagResult.error || "");
  if (tagResult.error) return;
  if (!app.project) return setError("drop-error", "Pick a project first.");
  if (!text.trim() && !app.files.length) return setError("drop-error", "Write something or add a file.");
  if (text.length > MAX_TEXT) return setError("drop-error", "That's over 100,000 characters. Trim it or attach it as a .txt.");
  if (totalSize() > MAX_TOTAL) return setError("drop-error", "Files are over 100 MB together. Remove something.");

  const meta = {
    client_drop_id: app.draftId,
    project: app.project,
    created: isoWithOffset(app.created || new Date()),
    type: app.type,
    tags: tagResult.tags,
    text,
    transcribe: $("drop-transcribe").checked,
  };
  const form = new FormData();
  form.append("meta", JSON.stringify(meta));
  for (const entry of app.files) form.append("files", entry.file, entry.file.name);

  app.sending = true;
  const button = $("drop-send");
  button.disabled = true;
  button.textContent = "Sending...";
  let response;
  try {
    response = await api("/drops", { method: "POST", body: form });
  } catch {
    setDot("offline");
    setError("drop-error", "Can't reach the PC. Check that Tailscale is on, then hit Drop it again. Nothing was lost.");
    return finishSending();
  }
  finishSending();
  if (response.status === 200 || response.status === 201) {
    const body = await response.json();
    const name = (app.projects.find((p) => p.id === body.project) || {}).name || body.project;
    clearDraft();
    toast(`Dropped into ${name}.`);
    return;
  }
  if (response.status === 401) return;
  const message = await errorMessage(response, `The PC answered with error ${response.status}.`);
  if ([400, 404, 411, 413, 415, 422].includes(response.status)) {
    setError("drop-error", `The PC refused this drop: ${message}`);
  } else {
    setError("drop-error", `The PC couldn't take it right now (${message}). Hit Drop it again in a bit. Nothing was lost.`);
  }
}

function finishSending() {
  app.sending = false;
  const button = $("drop-send");
  button.disabled = false;
  button.textContent = "Drop it";
}

function setupDropzone() {
  const zone = $("dropzone");
  const stop = (e) => { e.preventDefault(); e.stopPropagation(); };
  for (const name of ["dragenter", "dragover"]) {
    zone.addEventListener(name, (e) => { stop(e); zone.classList.add("over"); });
  }
  for (const name of ["dragleave", "drop"]) {
    zone.addEventListener(name, (e) => { stop(e); zone.classList.remove("over"); });
  }
  zone.addEventListener("drop", (e) => addFiles([...e.dataTransfer.files]));
  zone.addEventListener("keydown", (e) => {
    if (e.key === "Enter" || e.key === " ") { e.preventDefault(); $("file-input").click(); }
  });
  // Files dropped anywhere else on the page shouldn't make the browser open them.
  window.addEventListener("dragover", (e) => e.preventDefault());
  window.addEventListener("drop", (e) => {
    e.preventDefault();
    if (app.signedIn && currentView() === "drop" && e.dataTransfer.files.length) addFiles([...e.dataTransfer.files]);
  });
  $("file-input").addEventListener("change", (e) => {
    addFiles([...e.target.files]);
    e.target.value = "";
  });
  // Paste a screenshot anywhere on the Drop tab.
  document.addEventListener("paste", (e) => {
    if (!app.signedIn || currentView() !== "drop") return;
    const pasted = [...(e.clipboardData ? e.clipboardData.files : [])];
    if (!pasted.length) return;
    e.preventDefault();
    const stamp = isoWithOffset(new Date()).slice(0, 19).replace(/[-:]/g, "").replace("T", "-");
    addFiles(pasted.map((f, i) => new File([f], f.name && f.name !== "image.png" ? f.name
      : `screenshot-${stamp}${i ? `-${i + 1}` : ""}.${extensionOf(f.name) || "png"}`, { type: f.type })));
  });
}

// ---- builds --------------------------------------------------------------------------------------

function compareVersions(a, b) {
  const left = a ? a.split(".").map((n) => parseInt(n, 10) || 0) : [];
  const right = b ? b.split(".").map((n) => parseInt(n, 10) || 0) : [];
  if (!left.length || !right.length) return Math.min(left.length, 1) - Math.min(right.length, 1);
  for (let i = 0; i < Math.max(left.length, right.length); i++) {
    const d = (left[i] || 0) - (right[i] || 0);
    if (d) return d;
  }
  return 0;
}

/** Same rule as the app: current = highest version in the file name, then newest. */
function groupBuilds(builds) {
  const groups = new Map();
  for (const b of builds) {
    if (!groups.has(b.project)) groups.set(b.project, []);
    groups.get(b.project).push(b);
  }
  return [...groups.values()].map((list) => {
    list.sort((a, b) => compareVersions(b.version, a.version) || (Date.parse(b.modified) - Date.parse(a.modified)));
    return { name: list[0].project_name, current: list[0], older: list.slice(1) };
  }).sort((a, b) => Date.parse(b.current.modified) - Date.parse(a.current.modified));
}

function buildHref(b) {
  return `/builds/${encodeURIComponent(b.project)}/${encodeURIComponent(b.filename)}`;
}

async function loadBuilds() {
  const box = $("builds-list");
  if (!box.children.length) box.replaceChildren(el("p", { class: "muted", text: "Loading builds..." }));
  let builds;
  try {
    const response = await api("/builds");
    if (!response.ok) {
      if (response.status !== 401) box.replaceChildren(el("p", { class: "error", text: await errorMessage(response, "Couldn't load builds.") }));
      return;
    }
    builds = (await response.json()).builds;
  } catch {
    setDot("offline");
    box.replaceChildren(el("p", { class: "error", text: "Can't reach the PC. Check that Tailscale is on." }));
    return;
  }
  box.replaceChildren();
  const groups = groupBuilds(builds);
  if (!groups.length) {
    box.append(el("div", { class: "card empty" },
      el("p", { text: "No builds yet." }),
      el("p", { class: "small", text: "APKs in a project's builds folder on the PC show up here." })));
    return;
  }
  for (const g of groups) {
    const c = g.current;
    box.append(el("article", { class: "card build-card" },
      el("div", { class: "build-top" },
        el("div", { class: "build-meta" },
          el("h2", {}, g.name, " ", c.version ? el("span", { class: "badge", text: `v${c.version}` }) : null),
          el("span", { class: "file", text: c.filename }),
          el("span", { class: "muted small", text: `${formatSize(c.size)} · built ${timeAgo(c.modified)}` })),
        el("a", { class: "btn primary", href: buildHref(c), download: c.filename }, "Download")),
      g.older.length ? el("details", { class: "older" },
        el("summary", { text: `${g.older.length} older build${g.older.length > 1 ? "s" : ""}` }),
        el("ul", {}, ...g.older.map((b) => el("li", {},
          el("span", { class: "muted", text: `${b.version ? `v${b.version} · ` : ""}${timeAgo(b.modified)} · ${formatSize(b.size)}` }),
          el("a", { href: buildHref(b), download: b.filename, text: "Download" }))))) : null,
    ));
  }
}

// ---- activity ------------------------------------------------------------------------------------

function renderActivityFilter() {
  const select = $("activity-project");
  const chosen = select.value;
  select.replaceChildren(el("option", { value: "", text: "All projects" }),
    ...app.projects.map((p) => el("option", { value: p.id, text: p.name })));
  select.value = app.projects.some((p) => p.id === chosen) ? chosen : "";
}

/** "2026-11-28_201500_mini-player-bar-clips_6c8f.md" -> "mini player bar clips". */
function dropTitle(file) {
  const base = file.replace(/\.md$/, "").replace(/^\d{4}-\d{2}-\d{2}_\d{6}_/, "").replace(/_[0-9a-f]{4}$/, "");
  return base.replace(/-/g, " ") || file;
}

async function loadActivity() {
  const list = $("activity-list");
  if (!list.children.length) list.replaceChildren(el("li", { class: "empty", text: "Loading..." }));
  const project = $("activity-project").value;
  const query = `/drops/recent?limit=50${project ? `&project=${encodeURIComponent(project)}` : ""}`;
  let drops;
  try {
    const response = await api(query);
    if (!response.ok) {
      if (response.status !== 401) list.replaceChildren(el("li", { class: "empty error", text: await errorMessage(response, "Couldn't load activity.") }));
      return;
    }
    drops = (await response.json()).drops;
  } catch {
    setDot("offline");
    list.replaceChildren(el("li", { class: "empty error", text: "Can't reach the PC. Check that Tailscale is on." }));
    return;
  }
  list.replaceChildren();
  if (!drops.length) {
    list.append(el("li", { class: "empty", text: "Nothing dropped yet. Your drops from the phone and this page show up here." }));
    return;
  }
  const names = Object.fromEntries(app.projects.map((p) => [p.id, p.name]));
  const statusText = { pending: "Transcribing", done: "Transcribed", failed: "Transcript failed" };
  for (const d of drops) {
    const files = (d.attachments || []).length;
    list.append(el("li", { class: "clickable" },
      el("button", { type: "button", class: "open-drop", onclick: () => openDrop(d.client_drop_id) },
        el("div", { class: "grow" },
          el("span", { class: "title", text: dropTitle(d.file) }),
          el("span", { class: "muted small", text: `${names[d.project] || d.project}${files ? ` · ${files} file${files > 1 ? "s" : ""}` : ""}` })),
        d.transcription_status ? el("span", { class: `chip ${d.transcription_status}`, text: statusText[d.transcription_status] || d.transcription_status }) : null,
        el("span", { class: "when", title: d.received_at, text: timeAgo(d.received_at) }),
        el("span", { class: "chev", "aria-hidden": "true", text: "›" })),
    ));
  }
}

// ---- drop viewer ---------------------------------------------------------------------------------

function fileHref(dropId, name) {
  return `/drops/${encodeURIComponent(dropId)}/files/${encodeURIComponent(name)}`;
}

function formatWhen(iso) {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  return date.toLocaleString(undefined, { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
}

async function openDrop(dropId) {
  const dialog = $("drop-dialog");
  $("dd-title").textContent = "Loading...";
  $("dd-meta").textContent = "";
  $("dd-body").replaceChildren();
  if (!dialog.open) dialog.showModal();
  let d;
  try {
    const response = await api(`/drops/${encodeURIComponent(dropId)}`);
    if (!response.ok) {
      if (response.status === 401) return dialog.close();
      $("dd-title").textContent = "Can't open this drop";
      // A 404 without our JSON error means the server predates the viewer (0.9.0).
      const fallback = response.status === 404
        ? "The PC's server is older than this page. Restart the Binocucom server to open drops."
        : `The PC answered with error ${response.status}.`;
      $("dd-body").replaceChildren(el("p", { class: "error", text: await errorMessage(response, fallback) }));
      return;
    }
    d = await response.json();
  } catch {
    $("dd-title").textContent = "Can't reach the PC";
    $("dd-body").replaceChildren(el("p", { class: "error", text: "Check that Tailscale is on, then try again." }));
    return;
  }
  renderDrop(d);
}

function renderDrop(d) {
  const project = (app.projects.find((p) => p.id === d.project) || {}).name || d.project;
  const typeName = { note: "Note", bug: "Bug", idea: "Idea", ref: "Ref", link: "Link" }[d.type] || "Drop";
  $("dd-title").textContent = dropTitle(d.file);
  $("dd-meta").textContent = [typeName, project, `dropped ${formatWhen(d.received_at)}`,
    d.source === "binocucom-web" ? "from a browser" : d.source === "binocucom-phone" ? "from the phone" : null]
    .filter(Boolean).join(" · ");

  const body = $("dd-body");
  body.replaceChildren();

  const chips = [];
  if (d.filed) chips.push(el("span", { class: "chip done", text: "Filed by an agent" }));
  if (d.usage === "reference-only") chips.push(el("span", { class: "chip pending", text: "Reference only" }));
  for (const tag of d.tags) chips.push(el("span", { class: "chip", text: `#${tag}` }));
  if (chips.length) body.append(el("div", { class: "dd-tags" }, ...chips));

  if (!d.available) {
    body.append(el("p", { class: "notice", text: d.transcription_status === "pending"
      ? "Still waiting on the transcript. The note shows up in the project's inbox when it's done."
      : "This drop's note file was moved or deleted on the PC. Whatever is still there is below." }));
  }

  body.append(d.text.trim()
    ? el("div", { class: "drop-text", text: d.text })
    : el("div", { class: "drop-text empty-text", text: "No text, just files." }));

  if (d.late_transcript) {
    body.append(el("h3", { text: "Transcript (arrived later)" }), el("div", { class: "drop-text", text: d.late_transcript }));
  }

  const present = d.attachments.filter((a) => a.available);
  const images = present.filter((a) => a.kind === "image");
  const media = present.filter((a) => a.kind === "audio" || a.kind === "video");
  const others = present.filter((a) => !["image", "audio", "video"].includes(a.kind));
  const gone = d.attachments.filter((a) => !a.available);

  if (images.length) {
    body.append(el("h3", { text: images.length > 1 ? `Pictures (${images.length})` : "Picture" }),
      el("div", { class: "dd-images" }, ...images.map((a) =>
        el("a", { href: fileHref(d.client_drop_id, a.name), target: "_blank", rel: "noopener", title: "Open full size" },
          el("img", { src: fileHref(d.client_drop_id, a.name), alt: a.name, loading: "lazy" })))));
  }
  for (const a of media) {
    body.append(el("h3", { text: a.kind === "audio" ? "Voice note" : "Video" }),
      el(a.kind, { class: "dd-media", controls: true, preload: "metadata", src: fileHref(d.client_drop_id, a.name) }));
  }
  if (others.length || gone.length) {
    body.append(el("h3", { text: "Files" }), el("ul", { class: "dd-files" },
      ...others.map((a) => el("li", {},
        el("span", { class: "fname", text: a.name }),
        el("span", { class: "row" },
          el("span", { class: "muted small", text: a.size !== null ? formatSize(a.size) : "" }),
          el("a", { class: "btn", href: fileHref(d.client_drop_id, a.name), target: "_blank", rel: "noopener",
            download: a.kind === "file" ? a.name : null }, a.kind === "file" ? "Download" : "Open")))),
      ...gone.map((a) => el("li", {},
        el("span", { class: "fname", text: a.name }),
        el("span", { class: "muted small", text: "Moved or deleted on the PC" })))));
  }

  body.append(el("p", { class: "muted small", text: `File on the PC: ${d.file}${d.filed ? " (in inbox/done)" : " (in inbox)"}` }));
}

// ---- settings ------------------------------------------------------------------------------------

async function renderSettings() {
  await refreshHealth();
  const h = app.health || {};
  const whisper = { cuda: "Ready (graphics card)", cpu: "Ready (processor)", ready: "Ready",
    model_missing: "Speech model not downloaded", not_installed: "Not installed" };
  $("set-address").textContent = location.host;
  $("set-whisper").textContent = whisper[h.whisper] || h.whisper || "Unknown";
  $("set-waiting").textContent = String(h.transcriptions_waiting ?? 0);
  const mounted = h.projects || {};
  $("set-projects").replaceChildren(...app.projects.map((p) => el("li", {},
    el("span", { class: `dot ${mounted[p.id] ? "online" : "offline"}`, "aria-hidden": "true" }),
    el("span", { text: `${p.name}${mounted[p.id] ? "" : " (folder not available)"}` }))));
  $("set-version").textContent = `Page ${PAGE_VERSION} · Server ${h.version || "?"}`;
}

// ---- wiring --------------------------------------------------------------------------------------

function wire() {
  $("pair-button").addEventListener("click", startPairing);
  $("pair-cancel").addEventListener("click", () => { stopPairing(); showPairStart(); });
  $("token-form").addEventListener("submit", signInWithToken);
  $("signout").addEventListener("click", signOut);

  $("drop-form").addEventListener("submit", sendDrop);
  $("drop-clear").addEventListener("click", clearDraft);
  $("drop-text").addEventListener("input", touchDraft);
  $("drop-tags").addEventListener("input", () => { touchDraft(); setError("tags-error", ""); });
  $("drop-form").addEventListener("keydown", (e) => {
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) sendDrop(e);
  });
  for (const pill of $("type-pills").querySelectorAll(".pill")) {
    pill.addEventListener("click", () => { touchDraft(); setType(pill.dataset.type); });
  }
  setupDropzone();

  $("builds-refresh").addEventListener("click", loadBuilds);
  $("activity-refresh").addEventListener("click", loadActivity);
  $("activity-project").addEventListener("change", loadActivity);
  $("dd-close").addEventListener("click", () => $("drop-dialog").close());
  // Click on the dimmed backdrop (outside the box) closes it too.
  $("drop-dialog").addEventListener("click", (e) => { if (e.target === $("drop-dialog")) $("drop-dialog").close(); });

  window.addEventListener("hashchange", route);
  // Back from another tab or window: check the PC is still there.
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible" && app.signedIn) refreshHealth();
  });
}

wire();
setType("note");
newDraft();
boot();
