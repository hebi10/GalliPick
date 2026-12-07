import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const read = file => readFileSync(file, 'utf8');

test('admin hosting has an explicitly named target and cannot deploy another site accidentally', () => {
  const config = JSON.parse(read('firebase.json'));
  assert.equal(config.hosting.target, 'gallipick-admin');
  assert.equal(config.hosting.public, 'firebase/admin-web');
  assert.ok(!config.hosting.rewrites);
  assert.equal(config.functions.source, 'firebase/functions');
});

test('admin UI avoids direct Firestore, Play edits and embedded secrets', () => {
  const html = read('firebase/admin-web/index.html');
  const app = read('firebase/admin-web/app.js');
  const cfg = read('firebase/admin-web/config.js');
  assert.match(html, /lang="ko"/);
  assert.match(html, /<main\b/);
  assert.match(html, /로그아웃/);
  assert.match(html, /Google Play 결제 원장/);
  assert.match(app, /getAdminOverview/);
  assert.match(app, /gallipickAdmin/);
  assert.match(app, /httpsCallable/);
  assert.doesNotMatch(app, /(?:deleteDoc|updateDoc|addDoc|setDoc|query\()/);
  assert.match(cfg, /apiKey:\s*""/);
  assert.match(cfg, /appId:\s*""/);
  assert.match(cfg, /gallipick-production/);
});

test('member section is paginated and server-only, with no direct Firestore or HTML injection', () => {
  const html = read('firebase/admin-web/index.html');
  const app = read('firebase/admin-web/app.js');
  assert.match(html, /id="member-list"/);
  assert.match(html, /id="members-prev"/);
  assert.match(html, /id="members-next"/);
  assert.match(html, /id="members-refresh"/);
  assert.match(app, /getAdminMembers/);
  assert.match(app, /httpsCallable/);
  assert.match(app, /emailMasked/);
  assert.match(app, /document\.createElement/);
  assert.match(app, /replaceChildren/);
  assert.doesNotMatch(app, /\.innerHTML\s*=/);
  assert.doesNotMatch(app, /(?:deleteDoc|updateDoc|addDoc|setDoc|getDocs|collection\()/);
  assert.doesNotMatch(app, /requestAccountExit|resumeCloudAfterDeletion|processAccountExits/);
});

test('manual access remains separate from the read-only app and does not edit Play records or cloud files', () => {
  const script = read('firebase/admin-web/manual-grants.js');
  const app = read('firebase/admin-web/app.js');
  const html = read('firebase/admin-web/index.html');
  assert.match(script, /createManualGrantControl/);
  assert.match(script, /ISSUE_MANUAL_ACCESS/);
  assert.match(script, /REVOKE_MANUAL_ACCESS/);
  assert.match(script, /expectedRevision/);
  assert.match(script, /window\.confirm/);
  assert.match(script, /document\.createElement/);
  assert.doesNotMatch(script, /\.innerHTML\s*=/);
  assert.doesNotMatch(script, /(?:deleteDoc|updateDoc|addDoc|setDoc|collection\()/);
  assert.doesNotMatch(script, /requestAccountExit|processAccountExits|deleteUser/);
  assert.doesNotMatch(app, /manual-grants|getAdminManualGrant|issueAdminManualGrant|revokeAdminManualGrant/);
  assert.match(html, /Google Play 결제 원장/);
});

test('read-only deletion oversight does not wire the audited retry control', () => {
  const html = read('firebase/admin-web/index.html');
  const app = read('firebase/admin-web/app.js');
  const review = read('firebase/admin-web/deletion-reviews.js');
  assert.match(html, /id="deletion-review-list"/);
  assert.match(html, /id="purge-review-preview"/);
  assert.match(html, /id="purge-preview-list"/);
  assert.match(app, /getAdminDeletionReviews/);
  assert.match(app, /previewAdminExpiryPurge/);
  assert.doesNotMatch(app, /retryAdminFailedDeletion/);
  assert.match(review, /dryRunOnly/);
  assert.match(review, /deletionExecuted !== false/);
  assert.match(review, /RETRY_EXISTING_DELETION_ONLY/);
  assert.match(review, /api\.reauthenticate\(\)/);
  assert.match(review, /window\.confirm/);
  assert.match(review, /\.textContent/);
  assert.doesNotMatch(review, /\.innerHTML\s*=/);
  assert.doesNotMatch(review, /(?:deleteDoc|updateDoc|addDoc|setDoc|collection\()/);
  assert.doesNotMatch(review, /requestAccountExit|processAccountExits|deleteUser|deleteObject/);
  assert.doesNotMatch(app, /bulkDelete|deleteAllCloud/);
});

const fixtureSite = 'gallipick-admin-fixture';
const fixtureConfig = {
  apiKey: 'fixture-public-web-key',
  appId: '1:123456789:web:abc123',
  authDomain: 'gallipick-production.firebaseapp.com',
  projectId: 'gallipick-production',
};

function runAdminBrowserFixture(mode, hostname = fixtureSite + '.web.app') {
  const elements = new Map();
  class Element {
    hidden = true;
    disabled = false;
    children = [];
    handlers = new Map();
    text = '';

    set textContent(value) { this.text = value; this.children = []; }
    get textContent() { return this.text + this.children.map(child => child.textContent).join(''); }
    append(...children) { this.children.push(...children); }
    replaceChildren(...children) { this.children = children; }
    addEventListener(name, handler) { this.handlers.set(name, handler); }
    querySelector(selector) { return getElement(selector.slice(1)); }
  }
  function getElement(id) {
    if (!elements.has(id)) elements.set(id, new Element());
    return elements.get(id);
  }
  const ownerId = 'd'.repeat(64);
  const responses = {
    getAdminOverview: { checkedAtMs: 1733130000000, liveBillingRecords: 2, licenseBillingRecords: 1,
      pendingDeletionRequests: 1, manualReviewDeletionRequests: 1, purgeCandidatesPendingPlayRecheck: 0 },
    getAdminMembers: { pageSize: 15, nextPageToken: null, members: [{ ownerId, emailMasked: 't***@example.test',
      exitStatus: 'ACCOUNT:MANUAL_REVIEW', plans: [{ mode: 'live' }, { mode: 'license-test' }] }] },
    getAdminDeletionReviews: { displayLimit: 20, purgeReviews: [], deletionRequests: [
      { ownerId, deletionRequestId: 'e'.repeat(32), scope: 'ACCOUNT', status: 'MANUAL_REVIEW' },
    ] },
    previewAdminExpiryPurge: { dryRunOnly: true, deletionExecuted: false, items: [] },
  };
  const callableNames = [];
  const invoked = [];
  const auth = { currentUser: null };
  const user = { uid: 'fixture-admin', async getIdTokenResult() { return { claims: { gallipickAdmin: true } }; } };
  let onAuth;
  const context = {
    document: { getElementById: getElement, createElement: () => new Element() },
    window: { location: { hostname } },
    firebaseConfig: fixtureConfig,
    adminDeployment: { mode, siteId: fixtureSite },
    initializeApp: config => config,
    getAuth: () => auth,
    getFunctions: () => ({}),
    httpsCallable(_, name) {
      callableNames.push(name);
      return async () => {
        invoked.push(name);
        assert.ok(Object.hasOwn(responses, name), 'Fixture permits only read-only calls');
        return { data: responses[name] };
      };
    },
    onAuthStateChanged: (_, listener) => { onAuth = listener; },
    createManualGrantControl: () => { throw new Error('Read-only deployment renders a write control'); },
  };
  // Run the page and deletion panel with a local DOM and Firebase boundary. No network, sign-in or real data.
  const configSource = read('firebase/admin-web/config.js').replace(/^export /gm, '');
  context.isAdminReadOnlyDeployment = runInNewContext(
    configSource + '\ntypeof isAdminReadOnlyDeployment === "function" ? isAdminReadOnlyDeployment : undefined',
  );
  const deletionSource = read('firebase/admin-web/deletion-reviews.js').replace(/^export /gm, '');
  context.createDeletionReviewPanel = runInNewContext(deletionSource + '\ncreateDeletionReviewPanel', context);
  const appSource = read('firebase/admin-web/app.js').replace(/^import\s+[\s\S]*?\s+from\s+"[^"]+";\r?\n/gm, '');
  runInNewContext(appSource, context);
  return {
    callableNames, invoked, element: getElement,
    async signInAsFixture() { auth.currentUser = user; await onAuth(user); },
  };
}

test('read-only admin browser smoke authenticates and renders only fixture reads', async () => {
  const page = runAdminBrowserFixture('read-only');
  assert.deepEqual(page.callableNames.sort(),
    ['getAdminDeletionReviews', 'getAdminMembers', 'getAdminOverview', 'previewAdminExpiryPurge']);
  await page.signInAsFixture();
  assert.equal(page.element('live-billing').textContent, '2');
  assert.match(page.element('member-list').textContent, /t\*\*\*@example\.test/);
  assert.match(page.element('deletion-review-list').textContent, /삭제 요청/);
  assert.doesNotMatch(page.element('deletion-review-list').textContent, /재시도 요청/);
  await page.element('purge-review-preview').handlers.get('click')();
  assert.deepEqual(page.invoked, ['getAdminOverview', 'getAdminMembers', 'getAdminDeletionReviews', 'previewAdminExpiryPurge']);
  assert.match(page.element('purge-preview-status').textContent, /실제 삭제 0건/);
});

test('admin browser registers no Firebase calls when the read-only gate is not selected', () => {
  const page = runAdminBrowserFixture('write');
  assert.deepEqual(page.callableNames, []);
  assert.equal(page.element('signin').hidden, true);
});

test('the default Hosting site cannot initialize the dedicated read-only admin app', () => {
  const page = runAdminBrowserFixture('read-only', 'gallipick-production.web.app');
  assert.deepEqual(page.callableNames, []);
  assert.equal(page.element('signin').hidden, true);
});

test('read-only Hosting preflight requires an explicit, exact non-default site mapping', async () => {
  const { checkAdminHostingReadiness } = await import('./admin-hosting-readiness.mjs');
  const hosting = { target: 'gallipick-admin', public: 'firebase/admin-web' };
  const deployment = { mode: 'read-only', siteId: fixtureSite };
  const targets = siteIds => ({ 'gallipick-production': { hosting: { 'gallipick-admin': siteIds } } });
  const check = (mappedSites, target = deployment) => checkAdminHostingReadiness(
    hosting, mappedSites, fixtureConfig, target,
  );
  assert.deepEqual(check(targets([fixtureSite])), []);
  assert.match(check(targets(['gallipick-production'])).join(' '), /target/);
  assert.match(check(targets([fixtureSite, 'gallipick-production'])).join(' '), /target/);
  assert.match(check(undefined).join(' '), /target/);
  assert.match(check(targets([fixtureSite]), { ...deployment, mode: 'write' }).join(' '), /read-only/);
});
