// The household: people, and the phones that act for them.
import { api } from "./api.js";
import { attempt, confirm, dialog, el, row, rows, tool } from "./dom.js";
import { forgetCodes, phoneCode, phoneRow } from "./phone.js";

function nameDialog(title, value, action) {
  return dialog(title, (close) => {
    const input = el("input", { value, required: true, maxLength: 64, autocomplete: "off" });
    return [el("form", { onsubmit: attempt(async () => { await action(input.value); close(true); }) },
      el("label", { className: "field" }, title, input),
      el("div", { className: "actions" },
        el("button", { type: "button", className: "plain", onclick: () => close(false) }, "Cancel"),
        el("button", { className: "primary" }, "Save")))];
  });
}

export function peopleList(setup, people, devices) {
  const box = el("div");
  const refresh = async () => {
    [setup, people, devices] = await Promise.all([api.setup(), api.profiles(), api.devices()]);
    draw();
  };
  const after = (action) => attempt(async () => { if (await action()) await refresh(); });

  const addPhone = (person) => after(async () => {
    // A phone may have used the last code since this list was drawn.
    devices = await api.devices();
    await dialog(`Add a phone for ${person.displayName}`, (close) => [
      el("h2", {}, person.displayName),
      phoneCode(person, devices, setup),
      el("div", { className: "actions" }, el("button", { type: "button", className: "primary", onclick: () => close(true) }, "Done")),
    ]);
    return true;
  });

  const removePhone = (device) => after(async () => {
    if (!await confirm(`Remove ${device.name}?`, "Remove")) return false;
    await api.revoke(device.id);
    forgetCodes();
    return true;
  });

  const removePerson = (person) => after(async () => {
    if (!await confirm(`Remove ${person.displayName}? Their playlists, favorites and places are deleted.`, "Remove")) return false;
    await api.removeProfile(person.id);
    return true;
  });

  function draw() {
    const admins = people.filter((person) => person.role === "admin");
    box.replaceChildren(rows(
      people.flatMap((person) => [
        row("user", person.displayName, { className: "filled", end: [
          tool("pencil", "Rename", after(() => nameDialog("Name", person.displayName, (name) => api.rename(person.id, name)))),
          // The last admin has to stay.
          (person.role !== "admin" || admins.length > 1) && tool("trash-2", "Remove", removePerson(person)),
          tool("plus", "Add a phone", addPhone(person)),
        ].filter(Boolean) }),
        ...devices.filter((device) => device.profileId === person.id).map((device) => phoneRow(device, refresh, removePhone(device))),
      ]),
      row("plus", "Add a person", { onclick: after(() => nameDialog("Name", "", api.addProfile)) }),
    ));
  }
  draw();
  return box;
}
