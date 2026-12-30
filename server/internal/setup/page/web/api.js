// Talks to the server's API (api/public/openapi.yaml). The key replaces a
// cookie, which every other program on this computer could ask a browser for.

import { base, operations } from "./operations.gen.js";

const storage = "key";
let signedOut = () => {};
export const onSignedOut = (action) => { signedOut = action; };

async function send(method, path, body, type = "application/json") {
  let response;
  try {
    response = await fetch(path, {
      method,
      headers: {
        Authorization: `Bearer ${sessionStorage.getItem(storage) ?? ""}`,
        ...(body === undefined ? {} : { "Content-Type": type }),
      },
      body: body === undefined || type !== "application/json" ? body : JSON.stringify(body),
    });
  } catch {
    throw Object.assign(new Error("The server isn't answering."), { offline: true });
  }
  if (response.status === 401) {
    sessionStorage.removeItem(storage);
    signedOut();
    throw Object.assign(new Error("Signed out"), { signedOut: true });
  }
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    const text = problem.detail ?? problem.title ?? "That didn't work.";
    throw Object.assign(new Error(text[0].toUpperCase() + text.slice(1)), { status: response.status });
  }
  return response;
}

/** Calls an operation of the contract. Values fill the path's parameters. */
async function call(operation, { body, query, ...values } = {}) {
  const [method, template] = operations[operation];
  const path = template.replace(/\{(\w+)\}/g, (_, name) => encodeURIComponent(values[name]));
  const search = query ? `?${new URLSearchParams(query)}` : "";
  const response = await send(method, base + path + search, body);
  return response.status === 204 ? undefined : response.json();
}

export const api = {
  setup: () => call("getServerSetup"),
  change: (settings) => call("changeServerSetup", { body: settings }),
  backUp: () => call("backUpServer"),
  update: () => call("getServerUpdate"),
  install: (version) => call("installServerUpdate", { body: { version } }),
  roots: async () => (await call("listLibraryRoots")).roots,
  addRoot: (path, kind) => call("addLibraryRoot", { body: { path, kind } }),
  removeRoot: (rootId) => call("removeLibraryRoot", { rootId }),
  folders: (path) => call("browseServerFolders", { query: path && { path } }),
  profiles: async () => (await call("listProfiles")).items,
  addProfile: (displayName) => call("createProfile", { body: { displayName } }),
  rename: (profileId, displayName) => call("renameProfile", { profileId, body: { displayName } }),
  removeProfile: (profileId) => call("deleteProfile", { profileId }),
  devices: async () => (await call("listDevices")).items,
  approve: (deviceId) => call("approveDevice", { deviceId }),
  revoke: (deviceId) => call("revokeDevice", { deviceId }),
  pair: (person, homeOnly) => call("createPairing", { body: { profileId: person.id, profileName: person.displayName, homeOnly } }),
  qr: async (link) => (await send("POST", "/qr", link, "text/plain")).blob(),
};

/** Trades the code in the address for a key. Returns whether there is a key. */
export async function signIn() {
  const code = location.hash.slice(1);
  if (/^[A-Z2-7]{26}$/.test(code)) {
    // Out of the address bar and the history before anything else.
    history.replaceState(null, "", "/");
    const response = await fetch("/session", { method: "POST", body: JSON.stringify({ code }) }).catch(() => undefined);
    if (response?.ok) sessionStorage.setItem(storage, (await response.json()).key);
  }
  return sessionStorage.getItem(storage) !== null;
}
