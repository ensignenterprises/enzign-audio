// Code generated from api/public/openapi.yaml by `mise run gen`. DO NOT EDIT.
export const base = "/api/v1";
export const operations = {
  addLibraryRoot: ["POST", "/library/roots"],
  approveDevice: ["POST", "/devices/{deviceId}/approval"],
  backUpServer: ["POST", "/system/backups"],
  browseServerFolders: ["GET", "/library/folders"],
  changeServerSetup: ["PATCH", "/system/setup"],
  createPairing: ["POST", "/devices/pairings"],
  createProfile: ["POST", "/profiles"],
  deleteProfile: ["DELETE", "/profiles/{profileId}"],
  getServerSetup: ["GET", "/system/setup"],
  getServerUpdate: ["GET", "/system/update"],
  installServerUpdate: ["POST", "/system/update"],
  listDevices: ["GET", "/devices"],
  listLibraryRoots: ["GET", "/library/roots"],
  listProfiles: ["GET", "/profiles"],
  removeLibraryRoot: ["DELETE", "/library/roots/{rootId}"],
  renameProfile: ["PATCH", "/profiles/{profileId}"],
  revokeDevice: ["DELETE", "/devices/{deviceId}"],
};
