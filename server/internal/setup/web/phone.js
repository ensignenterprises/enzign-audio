// Pairing a phone: the QR code, and approving the phone that used it.
import { api } from "./api.js";
import { attempt, el, icon, row, rows, side, tool } from "./dom.js";

// A home code can't be withdrawn, and only three codes may be open, so one is
// used again until it expires or a phone takes it.
const homeCodes = new Map();

async function newCode(profile, homeOnly) {
  const kept = homeCodes.get(profile);
  if (homeOnly && kept && Date.parse(kept.expiresAt) - Date.now() > 30_000) return kept;
  const pairing = await api.pair(profile, homeOnly);
  if (pairing.homeOnly) homeCodes.set(profile, pairing);
  return pairing;
}

/**
 * Shows a code for a profile and the phones that arrive while it is open.
 * `known` lists the phones from before. Stops once it leaves the page.
 */
export function phoneCode(profile, known, awayFromHome, onApproved = () => {}) {
  const before = new Set(known.map((device) => device.id));
  const code = el("div", { className: "code" }, icon("loader-circle", "large spin"));
  const hint = el("p", { className: "muted center" }, "Scan with the Enzign Archive app");
  const phones = el("div", { "aria-live": "polite" });
  const box = el("div", { className: "phone" }, code, hint, phones);
  let image;
  let expiry;
  let shown = "";
  const approved = new Set();

  const draw = attempt(async () => {
    code.replaceChildren(icon("loader-circle", "large spin"));
    try {
      const pairing = await newCode(profile, !awayFromHome);
      const blob = await api.qr(pairing.link);
      URL.revokeObjectURL(image);
      image = URL.createObjectURL(blob);
      code.replaceChildren(el("img", { src: image, alt: "Pairing code" }));
      clearTimeout(expiry);
      expiry = setTimeout(() => box.isConnected && draw(), Date.parse(pairing.expiresAt) - Date.now());
    } catch (error) {
      code.replaceChildren(tool("rotate-cw", "Try again", draw));
      throw error;
    }
  });

  const poll = async () => {
    if (!box.isConnected) {
      clearTimeout(expiry);
      URL.revokeObjectURL(image);
      return;
    }
    const devices = await api.devices().catch(() => undefined);
    const arrived = devices?.filter((device) => !before.has(device.id));
    if (arrived && JSON.stringify(arrived) !== shown) {
      shown = JSON.stringify(arrived);
      if (arrived.length > 0) homeCodes.delete(profile);
      code.hidden = hint.hidden = arrived.length > 0;
      phones.replaceChildren(rows(arrived.map((device) => phoneRow(device, poll))));
      for (const device of arrived.filter((entry) => entry.status !== "pending" && !approved.has(entry.id))) {
        approved.add(device.id);
        onApproved(device);
      }
    }
  };
  const watch = async () => {
    await poll();
    if (box.isConnected) setTimeout(watch, 2000);
  };
  draw();
  setTimeout(watch, 500);
  return box;
}

/** One phone, with what an admin can do about it. */
export function phoneRow(device, refresh, remove) {
  const pending = device.status === "pending";
  const act = (action) => attempt(async () => { await action(device.id); await refresh(); });
  if (pending) {
    // The app shows the same short code, so nobody approves a stranger's phone.
    return row("smartphone", device.name, { className: "filled", end: [
      side(device.fingerprint ?? ""), tool("x", "Dismiss", act(api.revoke)), tool("check", "Approve", act(api.approve)),
    ] });
  }
  return row(remove ? "smartphone" : "check", device.name, {
    className: remove ? "nested" : "ok", end: remove ? [tool("x", "Remove", remove)] : [],
  });
}
