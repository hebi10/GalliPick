import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { adminDeployment, firebaseConfig, isAdminReadOnlyDeployment } from '../../firebase/admin-web/config.js';

export function checkAdminHostingReadiness(hosting, targets, config, deployment) {
  const problems = [];
  const target = 'gallipick-admin';
  const siteId = deployment?.siteId;
  if (hosting?.target !== target || hosting.public !== 'firebase/admin-web' || hosting.rewrites !== undefined) {
    problems.push('Firebase Hosting target must serve only the dedicated admin directory without rewrites.');
  }
  const sites = targets?.['gallipick-production']?.hosting?.[target];
  if (!Array.isArray(sites) || sites.length !== 1 || sites[0] !== siteId || !siteId) {
    problems.push('Firebase Hosting target must map to exactly the configured admin site in gallipick-production.');
  }
  if (!isAdminReadOnlyDeployment(config, deployment, siteId + '.web.app')) {
    problems.push('The public Firebase web configuration and a dedicated read-only Hosting site are required.');
  }
  return problems;
}

function readRepositoryJson(name) {
  return JSON.parse(readFileSync(new URL('../../' + name, import.meta.url), 'utf8'));
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try {
    const { hosting } = readRepositoryJson('firebase.json');
    let targets;
    try {
      ({ targets } = readRepositoryJson('.firebaserc'));
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    const problems = checkAdminHostingReadiness(hosting, targets, firebaseConfig, adminDeployment);
    if (problems.length) {
      problems.forEach(problem => console.error(problem));
      process.exitCode = 1;
    } else {
      console.log('Local read-only admin Hosting configuration is ready. Verify operating prerequisites separately.');
    }
  } catch {
    console.error('Could not read the Firebase Hosting configuration or target mapping.');
    process.exitCode = 1;
  }
}
