// The first start: a name, folders and the first phone.
import { api } from "./api.js";
import { attempt, el, icon, rows, show } from "./dom.js";
import { folderList } from "./folders.js";
import { phoneCode } from "./phone.js";
import { awayRow } from "./settings.js";

const STEPS = [["user", "Name"], ["folder", "Folders"], ["smartphone", "Phone"]];

function steps(current) {
  return el("ol", { className: "steps" }, STEPS.map(([image, name], index) =>
    el("li", { "aria-label": index < current ? `${name}, done` : name, "aria-current": index === current && "step" },
      icon(index < current ? "check" : image))));
}

export const owner = (people) => people.filter((person) => person.role === "admin")
  .reduce((first, person) => (Date.parse(person.createdAt) < Date.parse(first.createdAt) ? person : first));

const next = (label, onclick) => el("button", { type: "button", className: "primary", onclick }, label);

export function nameStep(people, finish) {
  const person = owner(people);
  const input = el("input", {
    value: person.displayName === "Owner" ? "" : person.displayName, required: true, maxLength: 64, autocomplete: "given-name",
  });
  show(steps(0), el("h1", {}, "Your name"),
    el("form", { onsubmit: attempt(async () => {
      await api.rename(person.id, input.value);
      await foldersStep(finish);
    }) },
    el("label", { className: "field" }, "Shown to your family", input),
    el("button", { className: "primary" }, "Next")));
}

async function foldersStep(finish) {
  const [setup, roots] = await Promise.all([api.setup(), api.roots()]);
  show(steps(1), el("h1", {}, "Your folders"), folderList(setup, roots), next("Next", attempt(() => phoneStep(finish))));
}

async function phoneStep(finish) {
  const [setup, people, devices] = await Promise.all([api.setup(), api.profiles(), api.devices()]);
  const draw = (state) => show(steps(2), el("h1", {}, "Your phone"),
    phoneCode(owner(people).displayName, devices, state.settings.awayFromHome),
    rows(awayRow(state, draw)),
    next("Done", attempt(async () => { await api.change({ finished: true }); await finish(); })));
  draw(setup);
}
