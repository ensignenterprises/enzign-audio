// Pairing a phone: the QR code, and approving the phone that used it.
import { api } from "./api.js";
import { attempt, el, icon, row, rows, side, tool } from "./dom.js";

// A home code can't be withdrawn, and only three codes may be open, so one is
// used again until it expires or a phone takes it. The key is the person's ID:
// a code keeps its person when names change.
const homeCodes = new Map();

/** Call after a phone was removed: it may have used a kept code. */
export const forgetCodes = () => homeCodes.clear();

/** `phones` identifies the person's phones: a new one may have used the code. */
async function newCode(person, homeOnly, phones, origin) {
  const kept = homeCodes.get(person.id);
  if (homeOnly && kept?.phones === phones && kept.address === origin && Date.parse(kept.expiresAt) - Date.now() > 30_000) return kept;
  const pairing = await api.pair(person, homeOnly);
  if (pairing.homeOnly) homeCodes.set(person.id, { ...pairing, phones });
  return pairing;
}

/**
 * Shows a code for a person and their phones that arrive while it is open.
 * `known` lists the phones from before. Stops once it leaves the page.
 */
export function phoneCode(person, known, setup) {
  const { awayFromHome } = setup.settings;
  const before = new Set(known.map((device) => device.id));
  const own = known.filter((device) => device.profileId === person.id).map((device) => device.id).sort().join();
  const code = el("div", { className: "code" }, icon("loader-circle", "large spin"));
  const hint = el("p", { className: "muted center" }, "Scan with the Enzign Archive app");
  const offline = el("p", { className: "notice", hidden: true }, icon("triangle-alert"),
    "Phones at home can't reach this server. Connect this PC to your home network, or turn on Away from home.");
  const phones = el("div", { "aria-live": "polite" });
  const box = el("div", { className: "phone" }, code, hint, offline, phones);
  let image;
  let expiry;
  let shown = "[]";
  let arrivals = 0;

  const reachable = () => awayFromHome || setup.homeAddress;
  const arrange = () => {
    offline.hidden = reachable() || arrivals > 0;
    code.hidden = hint.hidden = !reachable() || arrivals > 0;
  };
  const draw = attempt(async () => {
    arrange();
    if (!reachable()) return;
    code.replaceChildren(icon("loader-circle", "large spin"));
    try {
      const pairing = await newCode(person, !awayFromHome, own, setup.homeOrigin);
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
    // A home code ends when this PC's address changes.
    const fresh = awayFromHome ? undefined : await api.setup().catch(() => undefined);
    if (fresh && fresh.homeOrigin !== setup.homeOrigin) {
      setup = fresh;
      forgetCodes(); // also when the old address comes back later
      if (arrivals === 0) draw();
    }
    const devices = await api.devices().catch(() => undefined);
    const arrived = devices?.filter((device) => device.profileId === person.id && !before.has(device.id));
    if (arrived && JSON.stringify(arrived) !== shown) {
      shown = JSON.stringify(arrived);
      homeCodes.delete(person.id); // the code on screen is used up
      arrivals = arrived.length;
      if (arrivals === 0) draw();
      arrange();
      phones.replaceChildren(rows(arrived.map((device) => phoneRow(device, poll))));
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
  const act = (action) => attempt(async () => { await action(device.id); forgetCodes(); await refresh(); });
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
