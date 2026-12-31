// The setup page (docs/decisions/0030). Starts here.
import { api, onSignedOut, signIn } from "./api.js";
import { attempt, el, fail, icon, show } from "./dom.js";
import { folders, home, people } from "./home.js";
import { nameStep } from "./wizard.js";

function closed() {
  document.querySelectorAll("dialog").forEach((box) => box.close());
  show(icon("app-window", "large muted"), el("h1", {}, "Open this page again"),
    el("p", { className: "muted" }, "Use Enzign Archive Server in the Start menu, or run enzign-audio setup."));
}

async function start() {
  const [setup, devices] = await Promise.all([api.setup(), api.devices()]);
  if (!setup.settings.finished && devices.length === 0) {
    nameStep(await api.profiles(), start);
    return;
  }
  await ({ "#folders": folders, "#people": people }[location.hash] ?? home)();
}

onSignedOut(closed);
if (await signIn()) {
  addEventListener("hashchange", attempt(start));
  try {
    await start();
  } catch (error) {
    if (!error.signedOut) {
      closed();
      fail(error);
    }
  }
} else {
  closed();
}
