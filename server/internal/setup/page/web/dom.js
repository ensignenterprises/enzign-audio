// Small helpers for building the page. Text always goes in as text, never as
// HTML, because folder, phone and people names come from elsewhere.

/** Creates an element. Properties starting with "on" are event listeners. */
export function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (value === undefined || value === null || value === false) continue;
    if (name.startsWith("on")) node.addEventListener(name.slice(2), value);
    else if (name in node && !name.startsWith("aria")) node[name] = value;
    else node.setAttribute(name, value === true ? "" : value);
  }
  node.append(...children.flat().filter((child) => child !== null && child !== undefined && child !== false));
  return node;
}

export function icon(name, kind = "") {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("class", `icon ${kind}`.trim());
  svg.setAttribute("aria-hidden", "true");
  const use = document.createElementNS("http://www.w3.org/2000/svg", "use");
  use.setAttribute("href", `#i-${name}`);
  svg.append(use);
  return svg;
}

/** An icon button. Its label is also its tooltip. */
export const tool = (name, label, onclick) =>
  el("button", { type: "button", className: "tool", title: label, "aria-label": label, onclick }, icon(name));

export const side = (text) => el("span", { className: "side" }, text);

export function row(name, label, { end = [], onclick, className = "" } = {}) {
  const parts = [icon(name), el("span", { className: "name" }, label), end].flat();
  const classes = `row ${className}`.trim();
  return onclick
    ? el("button", { type: "button", className: classes, onclick }, parts)
    : el("div", { className: classes }, parts);
}

export function switchRow(name, label, checked, disabled, onchange) {
  const input = el("input", { type: "checkbox", className: "switch", role: "switch", checked, disabled, onchange });
  return el("label", { className: "row", title: disabled ? "Set in the start-up settings" : "" },
    icon(name), el("span", { className: "name" }, label), input);
}

export const rows = (...items) =>
  el("ul", { className: "rows" }, items.flat().filter(Boolean).map((item) => el("li", {}, item)));

/** Replaces the page and moves the keyboard and screen readers to its title. */
export function show(...content) {
  const view = document.getElementById("view");
  view.replaceChildren(...content.flat().filter(Boolean));
  const title = view.querySelector("h1");
  if (title) {
    title.tabIndex = -1;
    title.focus();
  }
}

/** Shows a dialog and resolves with what `close` gets, or undefined on Esc. */
export function dialog(label, build) {
  return new Promise((resolve) => {
    let result;
    const box = el("dialog", { "aria-label": label, onclose: () => {
      if (box.contains(message)) dismiss();
      box.remove();
      resolve(result);
    } });
    const close = (value) => { result = value; box.close(); };
    box.append(...build(close, box).filter(Boolean));
    document.body.append(box);
    box.showModal();
  });
}

export const confirm = (question, action) => dialog(question, (close) => [
  el("h2", {}, question),
  el("div", { className: "actions" },
    el("button", { type: "button", className: "plain", onclick: () => close(false) }, "Cancel"),
    el("button", { type: "button", className: "plain danger", onclick: () => close(true) }, action)),
]);

const message = document.getElementById("error");
let hide;

function dismiss() {
  clearTimeout(hide);
  message.hidden = true;
  document.body.append(message);
}

export function fail(error) {
  // An open dialog covers the page, so the message goes inside it.
  (document.querySelector("dialog[open]") ?? document.body).append(message);
  message.textContent = error.message;
  message.hidden = false;
  clearTimeout(hide);
  hide = setTimeout(dismiss, 8000);
}

/** Runs an action from a button or switch and shows what went wrong. */
export const attempt = (action) => async (event) => {
  event?.preventDefault?.();
  try {
    return await action(event);
  } catch (error) {
    if (!error.signedOut) fail(error);
    return undefined;
  }
};
