// The library's folders: the list, and the dialog that picks one.
import { api } from "./api.js";
import { attempt, confirm, dialog, el, icon, row, rows, side, tool } from "./dom.js";

export const KINDS = [
  { kind: "music", name: "Music", icon: "music" },
  { kind: "spoken", name: "Audiobooks", icon: "book-open" },
  { kind: "books", name: "Books", icon: "library" },
];

/** A list that redraws itself after each change. */
export function folderList(setup, roots) {
  const box = el("div");
  const refresh = async () => {
    [setup, roots] = await Promise.all([api.setup(), api.roots()]);
    draw();
  };
  const add = (kind) => attempt(async () => {
    const chosen = await pickFolder(setup, kind);
    if (!chosen) return;
    await refresh();
  });
  const remove = (path, action) => attempt(async () => {
    if (await confirm(`Stop using ${path}? Your files stay where they are.`, "Remove")) {
      await action();
      await refresh();
    }
  });
  const folderRow = (kind, path, action, warning) => row(warning ? "triangle-alert" : kind.icon, kind.name, {
    className: "filled path", end: [side(path), action && tool("x", "Remove", remove(path, action))],
  });

  function draw() {
    const items = KINDS.flatMap((kind) => {
      if (kind.kind === "books") {
        const path = setup.settings.ebookFolder;
        const fixed = setup.managed.includes("ebookFolder");
        if (path) return [folderRow(kind, path, fixed ? null : () => api.change({ ebookFolder: "" }))];
        return [row(kind.icon, kind.name, { end: [side("None")], onclick: fixed ? undefined : add("books") })];
      }
      const own = roots.filter((root) => root.kind === kind.kind);
      if (own.length > 0) {
        return own.map((root) => folderRow(kind, root.path, root.managed ? null : () => api.removeRoot(root.id), !root.available));
      }
      if (kind.kind === "music" && setup.musicFolder) {
        const accept = attempt(async () => { await api.addRoot(setup.musicFolder, "music"); await refresh(); });
        return [row(kind.icon, kind.name, { className: "path", end: [side(setup.musicFolder), tool("plus", "Add", accept)] })];
      }
      return [row(kind.icon, kind.name, { end: [side("None")], onclick: add(kind.kind) })];
    });
    box.replaceChildren(rows(items, row("plus", "Add a folder", { onclick: add("music") })));
  }
  draw();
  return box;
}

/** Lets the person browse to a folder, adds it, and resolves with true. */
function pickFolder(setup, chosenKind) {
  return dialog("Add a folder", (close) => {
    let here;
    let request = 0;
    const list = el("div", { className: "folders" });
    const path = el("p", { className: "muted small-text", "aria-live": "polite" });
    const use = el("button", { type: "button", className: "primary", disabled: true, onclick: attempt(async () => {
      use.disabled = true;
      try {
        const { value } = kinds.querySelector(":checked");
        await (value === "books" ? api.change({ ebookFolder: here }) : api.addRoot(here, value));
        close(true);
      } finally {
        use.disabled = false;
      }
    }) }, "Add");
    const kinds = el("fieldset", { className: "kinds", "aria-label": "What is in it" }, KINDS
      .filter(({ kind }) => kind !== "books" || !setup.managed.includes("ebookFolder"))
      .map(({ kind, name, icon: image }) => el("label", {},
        el("input", { type: "radio", name: "kind", value: kind, checked: kind === chosenKind }), icon(image), name)));

    async function open(folder) {
      const current = ++request;
      const found = await api.folders(folder);
      if (current !== request) return; // a later tap won
      here = found.path;
      use.disabled = !here;
      path.textContent = here ?? "This PC";
      const up = here && row("corner-left-up", "Back", { onclick: attempt(() => open(found.parent)) });
      list.replaceChildren(rows(up, found.folders.map((entry) =>
        row("folder", entry.name, { onclick: attempt(() => open(entry.path)), end: [icon("chevron-right")] }))));
      list.scrollTop = 0;
      list.querySelector("button")?.focus();
    }
    attempt(() => open())();
    return [
      kinds, path, list,
      el("div", { className: "actions" },
        el("button", { type: "button", className: "plain", onclick: () => close(false) }, "Cancel"), use),
    ];
  });
}
