// The page after setup: what the server is doing, and its settings.
import { api } from "./api.js";
import { attempt, confirm, el, icon, row, rows, show, side, switchRow, tool } from "./dom.js";
import { folderList } from "./folders.js";
import { peopleList } from "./people.js";
import { awayRow } from "./settings.js";

const count = new Intl.NumberFormat();
const days = new Intl.RelativeTimeFormat(undefined, { numeric: "auto" });

function day(time) {
  const midnight = (date) => new Date(date.getFullYear(), date.getMonth(), date.getDate());
  const text = days.format(Math.round((midnight(new Date(time)) - midnight(new Date())) / 86_400_000), "day");
  return text[0].toUpperCase() + text.slice(1);
}

const back = (title, content) => show(
  el("div", { className: "title" }, tool("arrow-left", "Back", () => { location.hash = ""; }), el("h1", {}, title)), content);

export async function folders() {
  const [setup, roots] = await Promise.all([api.setup(), api.roots()]);
  back("Folders", folderList(setup, roots));
}

export async function people() {
  const [setup, profiles, devices] = await Promise.all([api.setup(), api.profiles(), api.devices()]);
  back("People and phones", peopleList(setup, profiles, devices));
}

export async function home() {
  let [setup, roots, profiles, devices, update] = await Promise.all([
    api.setup(), api.roots(), api.profiles(), api.devices(), api.update().catch(() => undefined)]);
  const list = el("div");
  let timer;

  const running = (state) => row(state.scanning ? "loader-circle" : "check", "Running", {
    className: "filled ok", end: [side(`${count.format(state.tracks)} ${state.tracks === 1 ? "song" : "songs"}`)],
  });
  const change = (name) => async (event) => {
    const { target } = event;
    const next = await attempt(() => api.change({ [name]: target.checked }))(event);
    if (!next) target.checked = !target.checked;
    else if (next.homeMoved !== setup.homeMoved) draw(next);
    else setup = next;
  };
  const backUp = attempt(async (event) => {
    const button = event.currentTarget;
    button.disabled = true;
    button.querySelector(".side").replaceChildren(icon("loader-circle", "small spin"));
    try {
      setup.backup = await api.backUp();
    } finally {
      draw(setup);
    }
  });

  function draw(state) {
    setup = state;
    clearTimeout(timer);
    const folderCount = roots.length + (state.settings.ebookFolder ? 1 : 0);
    const waiting = devices.some((device) => device.status === "pending");
    const status = el("div", {}, running(state));
    const seen = attempt(async () => draw(await api.change({ homeMoveSeen: true })));
    list.replaceChildren(rows(
      status,
      state.homeMoved && row("triangle-alert", "This PC has a new address. Phones used only at home need a new code.", {
        className: "filled stopped", end: [tool("check", "Done", seen)] }),
      row("folder", "Folders", { end: [side(count.format(folderCount))], onclick: () => { location.hash = "folders"; } }),
      row(waiting ? "triangle-alert" : "users", "People and phones", {
        end: [side(count.format(profiles.length))], onclick: () => { location.hash = "people"; } }),
      awayRow(state, draw),
      switchRow("upload", "Everyone can upload", state.settings.memberUploads, state.managed.includes("memberUploads"), change("memberUploads")),
      state.canKeepAwake && switchRow("moon", "Keep this PC awake", state.settings.keepAwake, false, change("keepAwake")),
      row("archive", "Back up", { end: [side(state.backup ? day(state.backup.createdAt) : "Never")], onclick: backUp }),
      updateRow(update),
    ));
    if (state.backup) list.querySelector("li:has([href='#i-archive']) button").title = state.backup.path;
    const refresh = async () => {
      if (!list.isConnected) return;
      if (!document.hidden) {
        const fresh = await api.setup().catch(() => undefined);
        if (fresh && list.isConnected && fresh.homeMoved !== setup.homeMoved) {
          draw(fresh);
          return;
        }
        status.replaceChildren(fresh ? running(fresh) : row("triangle-alert", "Not running", { className: "filled stopped" }));
      }
      timer = setTimeout(refresh, 5000);
    };
    timer = setTimeout(refresh, 3000);
  }
  draw(setup);
  show(el("h1", {}, "Home"), list);
}

function updateRow(update) {
  if (!update) return undefined;
  if (update.state !== "available") return row("download", "Version", { end: [side(update.currentVersion)] });
  return row("download", "Update", { end: [side(update.version)], onclick: attempt(async () => {
    if (await confirm(`Install ${update.version}? Playback stops for a moment.`, "Update")) {
      await api.install(update.version);
      await home();
    }
  }) });
}
