// Populate this public Firebase web-app configuration only after the admin
// Hosting site and OAuth redirect domains are verified in Firebase Console.
// Never put service-account credentials, private keys, or user tokens here.
export const firebaseConfig = {
  apiKey: "",
  authDomain: "",
  projectId: "gallipick-production",
  appId: "",
};

export const adminDeployment = {
  mode: "read-only",
  siteId: "",
};

export function isAdminReadOnlyDeployment(config, deployment, hostname) {
  const project = "gallipick-production";
  const siteId = deployment?.siteId;
  return deployment?.mode === "read-only" && typeof siteId === "string"
    && /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/.test(siteId) && siteId !== project
    && config?.projectId === project
    && typeof config.apiKey === "string" && config.apiKey.trim() !== ""
    && typeof config.appId === "string" && config.appId.trim() !== ""
    && [project + ".firebaseapp.com", siteId + ".firebaseapp.com"].includes(config.authDomain)
    && [siteId + ".web.app", siteId + ".firebaseapp.com"].includes(hostname);
}
