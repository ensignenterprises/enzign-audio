// The away-from-home switch with its relay choice, shared by both screens.
import { api } from "./api.js";
import { attempt, dialog, el, switchRow, tool } from "./dom.js";

export function awayRow(setup, changed) {
  const { settings, managed } = setup;
  const toggle = switchRow("globe", "Away from home", settings.awayFromHome, managed.includes("awayFromHome"), async (event) => {
    const { target } = event;
    target.disabled = true;
    const next = await attempt(() => api.change({ awayFromHome: target.checked }))(event);
    target.disabled = false;
    if (next) changed(next);
    else target.checked = !target.checked;
  });
  const relay = tool("settings", "Relay", attempt(async () => {
    const next = await relayDialog(settings.relay);
    if (next) changed(next);
  }));
  relay.disabled = managed.includes("relay") || !settings.awayFromHome;
  return el("div", {}, el("div", { className: "with-tool" }, toggle, relay),
    settings.awayFromHome && el("p", { className: "note muted small-text" },
      "May use an encrypted relay. It can see that your devices connect, not what you play."));
}

function relayDialog(relay) {
  return dialog("Relay", (close) => {
    const host = el("input", { value: relay?.host ?? "", placeholder: "relay.example.com", autocomplete: "off" });
    const port = (value) => el("input", { type: "number", min: 1, max: 65535, required: true, value });
    const derp = port(relay?.derpPort ?? 443);
    const stun = port(relay?.stunPort ?? 3478);
    return [el("form", { onsubmit: attempt(async () => {
      close(await api.change({ relay: { host: host.value.trim(), derpPort: derp.valueAsNumber, stunPort: stun.valueAsNumber } }));
    }) },
    el("label", { className: "field" }, "Your own relay, or empty for the public ones", host),
    el("div", { className: "pair" },
      el("label", { className: "field" }, "DERP port", derp), el("label", { className: "field" }, "STUN port", stun)),
    el("p", { className: "muted small-text" }, "After a change, phones used away from home must pair again."),
    el("div", { className: "actions" },
      el("button", { type: "button", className: "plain", onclick: () => close() }, "Cancel"),
      el("button", { className: "primary" }, "Save")))];
  });
}
