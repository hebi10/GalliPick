import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import { BackupError, productionBackupPlan, PRODUCTION_BACKUP_PROTOCOL_VERSION, PRODUCTION_BACKUP_PREFIXES } from './backup.js';
import { billingSettings, createBillingService, PILOT_ACCOUNT_QUOTA_BYTES, PRODUCTION_PROJECT,
    productionBillingProfileForAccount, productionBillingProfiles, productionBillingSettings,
    reconcileRecentVoidedSubscriptions } from './cloud-billing.js';

const products = [
    { productId: 'cloud_small_test', basePlanId: 'monthly', quotaBytes: 100 },
    { productId: 'cloud_large_test', basePlanId: 'monthly', quotaBytes: 200 },
];
const user = uid => ({ uid, token: { firebase: { sign_in_provider: 'google.com' } } });
const accountId = uid => createHash('sha256').update(uid).digest('hex');
const token = n => `synthetic-test-purchase-token-${n}`;
const isCode = code => error => error.code === code;
const now = 1_800_000_000_000;

function createHarness({ enabled = true, acknowledge, tokenEscrow = null, settings = { enabled, products } } = {}) {
    const records = new Map();
    const purchases = new Map();
    const acknowledged = [];
    const catalogQueries = [];
    const usageQueries = [];
    let time = now;
    let pending = Promise.resolve();
    const db = {
        doc: path => ({ path, get: async () => ({ data: () => records.get(path) }) }),
        collection: path => ({ where: (field, operator, value) => ({ limit: maximum => {
            const query = { path, field, operator, value, maximum };
            function entries() {
                const prefix = `${path}/`;
                return [...records].filter(([key, record]) => key.startsWith(prefix)
                    && !key.slice(prefix.length).includes('/') && record[field] === value).slice(0, maximum);
            }
            return {
                count: () => ({ async get() {
                    catalogQueries.push(query);
                    return { data: () => ({ count: entries().length }) };
                } }),
                aggregate: () => ({ readUsage() {
                    usageQueries.push(query);
                    const matched = entries();
                    return { data: () => ({ count: matched.length,
                        bytes: matched.reduce((total, [, item]) => total + item.sizeBytes, 0) }) };
                } }),
            };
        } }) }),
        runTransaction(run, options) {
            const started = pending.then(async () => {
                const writes = new Map();
                const result = await run({
                    get: async ({ path, readUsage }) => {
                        if (readUsage) {
                            assert.equal(options?.readOnly, true);
                            return readUsage();
                        }
                        return { data: () => records.get(path) };
                    },
                    set: ({ path }, value) => writes.set(path, value),
                });
                for (const [path, value] of writes) records.set(path, value);
                return result;
            });
            pending = started.catch(() => {});
            return started;
        },
    };
    const play = {
        async get(value) {
            const entry = purchases.get(value);
            return typeof entry === 'function' ? entry() : entry;
        },
        async acknowledge(value, productId) {
            acknowledged.push([value, productId]);
            await acknowledge?.(value, records);
            purchases.get(value).acknowledgementState = 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED';
        },
    };
    const serviceFor = settings => createBillingService({ db, play, settings, tokenEscrow,
        pilotUsers: new Set(['owner-a', 'owner-b']), now: () => time });
    return { records, purchases, acknowledged, catalogQueries, usageQueries, service: serviceFor(settings), serviceFor, db,
        setTime: value => { time = value; } };
}

function subscription({ uid = 'owner-a', product = products[0], state = 'ACTIVE', expires = now + 20_000,
    acknowledged = true, testPurchase = {}, linkedPurchaseToken, recurringPrice,
    startTime = product?.kind === 'CLOUD' && product.basePlanId === 'annual'
        ? '2026-11-18T00:00:00Z' : new Date(now - 60_000).toISOString() } = {}) {
    return {
        testPurchase, linkedPurchaseToken, startTime,
        externalAccountIdentifiers: { obfuscatedExternalAccountId: accountId(uid) },
        subscriptionState: `SUBSCRIPTION_STATE_${state}`,
        acknowledgementState: `ACKNOWLEDGEMENT_STATE_${acknowledged ? 'ACKNOWLEDGED' : 'PENDING'}`,
        lineItems: [{ productId: product.productId, expiryTime: new Date(expires).toISOString(),
            offerDetails: { basePlanId: product.basePlanId }, autoRenewingPlan: { autoRenewEnabled: true, recurringPrice } }],
    };
}

test('billing defaults off outside the explicit dev pilot and rejects unsafe product caps', () => {
    const env = { GALLIPICK_BILLING_ENABLED: 'true', GALLIPICK_BILLING_TEST_PRODUCTS: JSON.stringify(products) };
    assert.equal(billingSettings('gallipick-dev', {}).enabled, false);
    assert.equal(billingSettings('other-project', env).enabled, false);
    assert.deepEqual(billingSettings('gallipick-dev', env), { enabled: true, products });
    assert.throws(() => billingSettings('gallipick-dev', { ...env, GALLIPICK_BILLING_TEST_PRODUCTS: JSON.stringify([
        { ...products[0], quotaBytes: PILOT_ACCOUNT_QUOTA_BYTES + 1 },
    ]) }), isCode('failed-precondition'));
});

test('verification rejects unapproved accounts, tokens bound to another UID, real payments, and off-catalog offers', async () => {
    const { purchases, service, acknowledged } = createHarness();
    purchases.set(token(1), subscription());
    purchases.set(token(2), subscription({ testPurchase: null }));
    purchases.set(token(3), subscription({ product: { ...products[0], basePlanId: 'other' } }));
    await assert.rejects(service.verify(null, { purchaseToken: token(1) }), isCode('unauthenticated'));
    await assert.rejects(service.verify(user('owner-b'), { purchaseToken: token(1) }), isCode('permission-denied'));
    await assert.rejects(service.verify(user('owner-a'), { purchaseToken: token(2) }), isCode('permission-denied'));
    await assert.rejects(service.verify(user('owner-a'), { purchaseToken: token(3) }), isCode('failed-precondition'));
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, false);
    assert.deepEqual(acknowledged, []);
});

test('persists verified entitlement before acknowledgement and retries without storing tokens', async () => {
    let attempts = 0;
    const { purchases, service, records } = createHarness({ acknowledge: async (value, docs) => {
        const saved = [...docs.values()];
        assert.ok(saved.some(record => record.entitlements && Object.keys(record.entitlements).length === 1));
        assert.equal(JSON.stringify(saved).includes(value), false);
        if (++attempts === 1) throw new Error('synthetic transient acknowledgement error');
    } });
    const input = { purchaseToken: token(1) };
    purchases.set(token(1), subscription({ acknowledged: false }));
    await assert.rejects(service.verify(user('owner-a'), input), isCode('unavailable'));
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, true);
    assert.equal((await service.verify(user('owner-a'), input)).activeProductId, products[0].productId);
    assert.equal((await service.verify(user('owner-a'), input)).uploadAllowed, true);
    assert.equal(attempts, 2);
    assert.equal(JSON.stringify([...records]).includes(token(1)), false);
});

test('a held or expired alternate cannot replace a valid subscription and upload quota expires', async () => {
    const { purchases, service, db, setTime } = createHarness();
    purchases.set(token(1), subscription());
    purchases.set(token(2), subscription({ product: products[1], state: 'ON_HOLD', acknowledged: false }));
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    await service.verify(user('owner-a'), { purchaseToken: token(2) });
    const owner = accountId('owner-a');
    const quota = () => db.runTransaction(transaction => service.uploadQuota(transaction, owner, 60));
    assert.equal(await quota(), 60);
    assert.equal((await service.getPlan(user('owner-a'))).activeProductId, products[0].productId);
    setTime(now + 20_000);
    assert.equal(await quota(), 0);
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, false);
});

test('paid replacement retires the older token without a stale callback regranting it', async () => {
    const { purchases, service } = createHarness();
    purchases.set(token(1), subscription({ product: products[1] }));
    purchases.set(token(2), subscription({ linkedPurchaseToken: token(1) }));
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    await service.verify(user('owner-a'), { purchaseToken: token(2) });
    assert.equal((await service.verify(user('owner-a'), { purchaseToken: token(1) })).activeProductId, products[0].productId);
});

test('a replacement already on hold retires the older entitlement', async () => {
    const { purchases, service } = createHarness();
    purchases.set(token(1), subscription({ product: products[1] }));
    purchases.set(token(2), subscription({ state: 'ON_HOLD', linkedPurchaseToken: token(1) }));
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    assert.equal((await service.verify(user('owner-a'), { purchaseToken: token(2) })).uploadAllowed, false);
    assert.equal((await service.verify(user('owner-a'), { purchaseToken: token(1) })).uploadAllowed, false);
});

test('a canceled pending payment leaves the previous subscription available', async () => {
    const { purchases, service } = createHarness();
    purchases.set(token(1), subscription({ product: products[1] }));
    purchases.set(token(2), subscription({ state: 'PENDING_PURCHASE_CANCELED', linkedPurchaseToken: token(1) }));
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    assert.equal((await service.verify(user('owner-a'), { purchaseToken: token(2) })).quotaBytes, 200);
});

test('later verification wins if a stale Play result returns after the newer result', async () => {
    const { purchases, service } = createHarness();
    let release;
    let started;
    const entered = new Promise(resolve => { started = resolve; });
    purchases.set(token(1), () => { started(); return new Promise(resolve => { release = resolve; }); });
    const pending = assert.rejects(service.verify(user('owner-a'), { purchaseToken: token(1) }), isCode('aborted'));
    await entered;
    purchases.set(token(1), subscription({ state: 'EXPIRED', expires: now - 1 }));
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    release(subscription());
    await pending;
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, false);
});

test('Play notifications use canonical state and do not process another Android package', async () => {
    const { purchases, service } = createHarness();
    purchases.set(token(1), subscription());
    const event = { packageName: 'com.hebi.gallipick', subscriptionNotification: {
        notificationType: 2, purchaseToken: token(1),
    } };
    assert.equal(await service.reconcileNotification({ ...event, packageName: 'other.package' }), false);
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, false);
    assert.equal(await service.reconcileNotification(event), true);
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, true);
    purchases.set(token(1), subscription({ state: 'EXPIRED', expires: now - 1 }));
    assert.equal(await service.reconcileNotification(event), true);
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, false);
});

test('a permanently unavailable Play token removes the saved quota for its bound account', async () => {
    const { purchases, service } = createHarness();
    const event = { packageName: 'com.hebi.gallipick', subscriptionNotification: { purchaseToken: token(1) } };
    purchases.set(token(1), subscription());
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    purchases.set(token(1), () => { throw new BackupError('not-found', 'Purchase permanently unavailable'); });
    await assert.rejects(service.verify(user('owner-b'), { purchaseToken: token(1) }), isCode('permission-denied'));
    assert.equal((await service.getPlan(user('owner-a'))).quotaBytes, 100);
    assert.equal(await service.reconcileNotification(event), true);
    assert.equal((await service.getPlan(user('owner-a'))).quotaBytes, 0);
    purchases.set(token(1), subscription());
    assert.equal(await service.reconcileNotification(event), false);
    assert.equal((await service.verify(user('owner-a'), { purchaseToken: token(1) })).quotaBytes, 0);
});

test('permanent provider errors cannot create a binding for an unseen token', async () => {
    const { purchases, service } = createHarness();
    purchases.set(token(1), () => { throw new BackupError('not-found', 'Purchase permanently unavailable'); });
    await assert.rejects(service.verify(user('owner-a'), { purchaseToken: token(1) }), isCode('not-found'));
    purchases.set(token(1), subscription({ uid: 'owner-b' }));
    assert.equal((await service.verify(user('owner-b'), { purchaseToken: token(1) })).quotaBytes, 100);
});

test('a confirmed plan remains available until its Play expiry without a new device verification', async () => {
    const { purchases, service, setTime } = createHarness();
    purchases.set(token(1), subscription({ expires: now + 60 * 60 * 1000 }));
    await service.verify(user('owner-a'), { purchaseToken: token(1) });
    setTime(now + 15 * 60 * 1000);
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, true);
    setTime(now + 60 * 60 * 1000);
    assert.equal((await service.getPlan(user('owner-a'))).uploadAllowed, false);
});

const productionEnv = (mode, uids = '', emails = '') => ({ GALLIPICK_PRODUCTION_AD_FREE_ENABLED: 'true',
    GALLIPICK_PRODUCTION_BILLING_MODE: mode, GALLIPICK_PRODUCTION_BILLING_TEST_UIDS: uids,
    GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS: emails });
const cloudEnv = (mode, uids = '') => ({ ...productionEnv(mode, uids), GALLIPICK_PRODUCTION_CLOUD_ENABLED: 'true',
    GALLIPICK_PRODUCTION_CLOUD_MAX_ORIGINAL_BYTES: '268435456',
    ...(mode === 'live' ? { GALLIPICK_PRODUCTION_CLOUD_LIVE_ENABLED: 'true' } : {}) });
const live = productionBillingSettings(PRODUCTION_PROJECT, productionEnv('live'));
const license = productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test', 'owner-a'));
const liveCloud = productionBillingSettings(PRODUCTION_PROJECT, cloudEnv('live'));
const licenseCloud = productionBillingSettings(PRODUCTION_PROJECT, cloudEnv('license-test', 'owner-a'));
const [monthly, annual] = live.products;
const productId = 'gallipick_ad_free';
const verify = (service, uid, purchaseToken) => service.verify(user(uid), { purchaseToken, cloudProtocolVersion: 1 });
const renewalEvent = purchaseToken => ({ packageName: 'com.hebi.gallipick', subscriptionNotification: { purchaseToken } });
const cloudOffer = (gb, base = 'monthly') => liveCloud.verificationProducts.find(item =>
    item.productId === `gallipick_cloud_${gb}gb` && item.basePlanId === base);
const checkoutCloud = productionBillingSettings(PRODUCTION_PROJECT, { ...cloudEnv('license-test', 'owner-a,owner-b'),
    GALLIPICK_PRODUCTION_CLOUD_UPLOADS_PAUSED: 'false' });

test('only the authenticated ordinary catalog is counted for an opted-in production overview', async () => {
    const { service, records, catalogQueries } = createHarness({ settings: licenseCloud });
    const owner = accountId('owner-a');
    const path = `gallipickProductionLicenseBackupAccounts/${owner}/originals`;
    records.set(`${path}/one`, { state: 'VERIFIED' });
    records.set(`${path}/two`, { state: 'VERIFIED' });
    records.set(`${path}/pending`, { state: 'PENDING' });
    records.set(`gallipickProductionLicenseBackupVaultAccounts/${owner}/originals/private`, { state: 'VERIFIED' });
    records.set(`gallipickProductionBackupAccounts/${owner}/originals/live`, { state: 'VERIFIED' });
    records.set(`gallipickProductionLicenseBackupAccounts/${accountId('owner-b')}/originals/other`, { state: 'VERIFIED' });
    const input = { includeVerifiedCount: true, cloudProtocolVersion: 1, uid: 'owner-b' };

    assert.equal((await service.getPlan(user('owner-a'))).verifiedMediaCount, undefined);
    assert.equal((await service.getPlan(user('owner-a'), { includeVerifiedCount: true })).verifiedMediaCount, undefined);
    await assert.rejects(service.getPlan(user('owner-b'), input), isCode('permission-denied'));
    assert.deepEqual(catalogQueries, []);
    assert.equal((await service.getPlan(user('owner-a'), input)).verifiedMediaCount, 2);
    assert.deepEqual(catalogQueries, [{ path, field: 'state', operator: '==', value: 'VERIFIED', maximum: 20_000 }]);
});

test('empty, bounded and unavailable catalog aggregation preserve the original plan and usage', async () => {
    const { service, db, records, catalogQueries } = createHarness();
    const owner = accountId('owner-a');
    const path = `gallipickBackupAccounts/${owner}/originals`;
    const input = { includeVerifiedCount: true };
    records.set(`gallipickBackupAccounts/${owner}`, { allocatedBytes: 512 });
    assert.equal((await service.getPlan(user('owner-a'), input)).verifiedMediaCount, 0);
    for (let index = 0; index < 250; index++) records.set(`${path}/${index}`, { state: 'VERIFIED' });
    assert.equal((await service.getPlan(user('owner-a'), input)).verifiedMediaCount, null);
    assert.equal(catalogQueries.at(-1).maximum, 250);
    db.collection = () => { throw new Error('Aggregation unavailable'); };
    const plan = await service.getPlan(user('owner-a'), input);
    assert.equal(plan.verifiedMediaCount, null);
    assert.equal(plan.usedBytes, 512);
});

test('opted-in production overview splits quota across both protocols and both catalogs for this billing scope', async () => {
    const { service, records, usageQueries } = createHarness({ settings: licenseCloud });
    const owner = accountId('owner-a');
    const namespace = 'gallipickProductionLicenseBackup';
    records.set(`${namespace}Accounts/${owner}`, { allocatedBytes: 150, files: 7 });
    const catalogs = ['', 'Vault', 'Resumable', 'VaultResumable'].map(suffix => `${namespace}${suffix}Accounts/${owner}/originals`);
    catalogs.forEach((path, index) => records.set(`${path}/verified`, { state: 'VERIFIED', sizeBytes: 10 * (index + 1) }));
    records.set(`${catalogs[0]}/reserved`, { state: 'RESERVED', sizeBytes: 20 });
    records.set(`${catalogs[2]}/verifying`, { state: 'VERIFYING', sizeBytes: 20 });
    records.set(`${catalogs[3]}/failed`, { state: 'FAILED', sizeBytes: 10 });
    records.set(`gallipickProductionBackupAccounts/${owner}/originals/live`, { state: 'VERIFIED', sizeBytes: 200 });
    records.set(`${namespace}Accounts/${accountId('owner-b')}/originals/other`, { state: 'VERIFIED', sizeBytes: 200 });
    const request = { cloudProtocolVersion: PRODUCTION_BACKUP_PROTOCOL_VERSION };
    assert.equal((await service.getPlan(user('owner-a'), request)).verifiedBytes, undefined);
    assert.deepEqual(usageQueries, []);

    const split = await service.getPlan(user('owner-a'), { ...request, includeUsageBreakdown: true });
    assert.equal(split.usedBytes, 150);
    assert.equal(split.verifiedBytes, 100);
    assert.equal(split.reservedBytes, 50);
    assert.deepEqual(usageQueries.map(query => query.path).sort(), catalogs.sort());
    assert.ok(usageQueries.every(query => query.maximum === 8 && query.field === 'state' && query.value === 'VERIFIED'));
});

test('usage breakdown hides untrustworthy subtotals and leaves the existing plan available', async () => {
    const { service, records, db } = createHarness({ settings: licenseCloud });
    const owner = accountId('owner-a');
    const path = `gallipickProductionLicenseBackupAccounts/${owner}`;
    const request = { cloudProtocolVersion: PRODUCTION_BACKUP_PROTOCOL_VERSION, includeUsageBreakdown: true };
    const plan = () => service.getPlan(user('owner-a'), request);
    const empty = await plan();
    assert.equal(empty.verifiedBytes, 0);
    assert.equal(empty.reservedBytes, 0);

    records.set(path, { allocatedBytes: 15, files: 1 });
    records.set(`${path}/originals/one`, { state: 'RESERVED', sizeBytes: 15 });
    const pending = await plan();
    assert.equal(pending.verifiedBytes, 0);
    assert.equal(pending.reservedBytes, 15);

    records.set(`${path}/originals/one`, { state: 'VERIFIED', sizeBytes: 15 });
    const finalized = await plan();
    assert.equal(finalized.usedBytes, 15);
    assert.equal(finalized.verifiedBytes, 15);
    assert.equal(finalized.reservedBytes, 0);

    records.set(`${path}/originals/one`, { state: 'VERIFIED', sizeBytes: 16 });
    const inconsistent = await plan();
    assert.equal(inconsistent.usedBytes, 15);
    assert.equal(inconsistent.verifiedBytes, undefined);
    assert.equal(inconsistent.reservedBytes, undefined);

    db.collection = () => { throw new Error('Aggregation unavailable'); };
    const unavailable = await plan();
    assert.equal(unavailable.usedBytes, 15);
    assert.equal(unavailable.verifiedBytes, undefined);
    assert.equal(unavailable.reservedBytes, undefined);
});

test('a reservation between plan read and aggregation never mixes different allocation totals', async () => {
    const { service, db, records, usageQueries } = createHarness({ settings: licenseCloud });
    const path = `gallipickProductionLicenseBackupAccounts/${accountId('owner-a')}`;
    records.set(path, { allocatedBytes: 20, files: 1 });
    const runTransaction = db.runTransaction;
    db.runTransaction = (run, options) => {
        if (options?.readOnly) records.set(path, { allocatedBytes: 30, files: 2 });
        return runTransaction(run, options);
    };
    const plan = await service.getPlan(user('owner-a'), {
        cloudProtocolVersion: PRODUCTION_BACKUP_PROTOCOL_VERSION, includeUsageBreakdown: true,
    });
    assert.equal(plan.usedBytes, 20);
    assert.equal(plan.verifiedBytes, undefined);
    assert.equal(plan.reservedBytes, undefined);
    assert.deepEqual(usageQueries, []);
});

test('only fresh verification of the sole active token returns its Play recurring price for a replacement', async () => {
    const { service, purchases, records } = createHarness({ settings: checkoutCloud });
    const recurringPrice = { currencyCode: 'USD', units: '7', nanos: 490_000_000 };
    purchases.set(token(1), subscription({ product: cloudOffer(10), recurringPrice }));
    purchases.set(token(2), subscription({ product: annual, recurringPrice }));
    const plan = await verify(service, 'owner-a', token(1));
    assert.equal(plan.replacementSourceAllowed, true);
    assert.deepEqual(plan.replacementSourcePrice, { amountMicros: 7_490_000, currencyCode: 'USD' });
    assert.equal(plan.scheduledReplacement, null);
    assert.equal(JSON.stringify(plan).includes(token(1)), false);
    assert.equal(JSON.stringify([...records]).includes(token(1)), false);
    assert.equal((await service.getPlan(user('owner-a'))).replacementSourceAllowed, false);
    assert.equal((await service.verify(user('owner-a'), { purchaseToken: token(1) })).replacementSourceAllowed, false);
    await assert.rejects(verify(service, 'owner-b', token(1)), isCode('permission-denied'));

    assert.equal((await verify(service, 'owner-a', token(2))).replacementSourceAllowed, false);
    assert.equal((await verify(service, 'owner-a', token(1))).replacementSourceAllowed, false);
});

test('paused checkout, inactive renewal and an imprecise Play price cannot authorize a replacement', async () => {
    const { service, serviceFor, purchases } = createHarness({ settings: checkoutCloud });
    const price = { currencyCode: 'KRW', units: '1900' };
    const active = subscription({ product: cloudOffer(10), recurringPrice: price });
    purchases.set(token(1), active);
    assert.equal((await verify(serviceFor(licenseCloud), 'owner-a', token(1))).replacementSourceAllowed, false);
    for (const current of [
        subscription({ product: cloudOffer(10), state: 'IN_GRACE_PERIOD', recurringPrice: price }),
        subscription({ product: cloudOffer(10), acknowledged: false, recurringPrice: price }),
        subscription({ product: cloudOffer(10), recurringPrice: { ...price, nanos: 1 } }),
        { ...active, lineItems: [{ ...active.lineItems[0], autoRenewingPlan: { autoRenewEnabled: false, recurringPrice: price } }] },
    ]) {
        purchases.set(token(1), current);
        const plan = await verify(service, 'owner-a', token(1));
        assert.equal(plan.replacementSourceAllowed, false);
        assert.equal(plan.replacementSourcePrice, null);
        assert.equal(plan.quotaBytes, 10_000_000_000);
    }
});

test('paid Cloud requires an explicit project-scoped rollout and bounded original size', async () => {
    for (const value of [undefined, '0', '-64', '268435457', '64.5', '2e7', ' 256 ']) {
        const disabled = productionBillingSettings(PRODUCTION_PROJECT, { ...cloudEnv('live'),
            GALLIPICK_PRODUCTION_CLOUD_MAX_ORIGINAL_BYTES: value });
        assert.equal(disabled.cloudEnabled, false);
        assert.equal(disabled.maxOriginalBytes, null);
        assert.deepEqual(disabled.products, live.products);
    }
    const flagOff = { ...cloudEnv('live'), GALLIPICK_PRODUCTION_CLOUD_ENABLED: 'false' };
    assert.equal(productionBillingSettings(PRODUCTION_PROJECT, flagOff).cloudEnabled, false);
    const noLiveApproval = { ...cloudEnv('license-test'), ...productionEnv('live') };
    const adOnlyLive = productionBillingSettings(PRODUCTION_PROJECT, noLiveApproval);
    assert.equal(adOnlyLive.cloudEnabled, false);
    assert.deepEqual(adOnlyLive.products, live.products);
    assert.equal(productionBillingSettings('gallipick-dev', cloudEnv('live')).cloudEnabled, false);
    assert.equal(liveCloud.maxOriginalBytes, 268_435_456);
    assert.equal(liveCloud.products.length, 5);
    assert.equal(liveCloud.verificationProducts.length, 8);
    assert.equal(liveCloud.products.filter(product => product.kind === 'CLOUD').length, 3);
    assert.equal(liveCloud.products.every(product =>
        product.kind !== 'CLOUD' || product.basePlanId === 'monthly'), true);
    for (const base of ['monthly', 'annual']) {
        for (const gb of [10, 50, 100]) {
            assert.deepEqual(cloudOffer(gb, base), {
                productId: `gallipick_cloud_${gb}gb`, basePlanId: base, kind: 'CLOUD', quotaBytes: gb * 1_000_000_000,
            });
        }
    }
    const { service, purchases } = createHarness({ settings: live });
    assert.deepEqual((await service.getPlan(user('owner-a'))).products, live.products);
    purchases.set(token(1), subscription({ product: cloudOffer(10), testPurchase: null }));
    const existingCloud = await verify(service, 'owner-a', token(1));
    assert.equal(existingCloud.activeProductId, cloudOffer(10).productId);
    assert.equal(existingCloud.quotaBytes, 0);
    assert.equal(existingCloud.uploadAllowed, false);
    assert.throws(() => service.authorizeBackup(user('owner-a')), isCode('failed-precondition'));
});

test('paid Cloud uses exact verified quota and reports scoped usage for the signed-in owner', async () => {
    const { service, purchases, db, records, setTime } = createHarness({ settings: liveCloud });
    const uid = 'owner-a';
    const auth = user(uid);
    const owner = accountId(uid);
    const quota = (ceiling = 100_000_000_000) =>
        db.runTransaction(transaction => service.uploadQuota(transaction, owner, ceiling));
    assert.equal(service.authorizeBackup(auth), owner);
    assert.equal((await service.getPlan(auth)).backupAvailable, true);
    assert.equal(await quota(), 0);
    purchases.set(token(1), subscription({ product: cloudOffer(50, 'annual'), state: 'CANCELED', testPurchase: null }));
    purchases.set(token(2), subscription({ product: monthly, testPurchase: null }));
    const usage = `gallipickProductionBackupAccounts/${owner}`;
    records.set(usage, { allocatedBytes: 12_000_000_000 });
    records.set(`gallipickProductionLicenseBackupAccounts/${owner}`, { allocatedBytes: 90_000_000_000 });
    await assert.rejects(verify(service, 'owner-b', token(1)), isCode('permission-denied'));
    let plan = await verify(service, uid, token(1));
    assert.equal(plan.testPurchasesOnly, false);
    assert.equal(plan.activeProductId, 'gallipick_cloud_50gb');
    assert.equal(plan.activeBasePlanId, 'annual');
    assert.equal(plan.expiresAtMs, now + 20_000);
    assert.equal(plan.adFreeProductId, null);
    assert.equal(plan.quotaBytes, 50_000_000_000);
    assert.equal(plan.usedBytes, 12_000_000_000);
    assert.equal(plan.uploadAllowed, true);
    assert.equal(await quota(), 50_000_000_000);
    assert.equal(await quota(42_000_000_000), 42_000_000_000);
    await assert.rejects(quota(NaN), isCode('failed-precondition'));

    records.set(usage, { allocatedBytes: 50_000_000_000 });
    plan = await verify(service, uid, token(2));
    assert.equal(plan.uploadAllowed, false);
    assert.equal(plan.adFreeProductId, productId);
    assert.equal(plan.adFreeBasePlanId, 'monthly');
    assert.equal(plan.activeProductId, 'gallipick_cloud_50gb');

    setTime(now + 20_000);
    plan = await service.getPlan(auth);
    assert.equal(plan.backupAvailable, true);
    assert.equal(plan.quotaBytes, 0);
    assert.equal(plan.usedBytes, 50_000_000_000);
    assert.equal(plan.uploadAllowed, false);
    assert.equal(await quota(), 0);
    assert.equal(service.authorizeBackup(auth), owner);
});

test('test and live Cloud keep paid plans and usage isolated and reject pending or unknown offers', async () => {
    const { service, serviceFor, purchases, records } = createHarness({ settings: licenseCloud });
    const paid = serviceFor(liveCloud);
    const uid = 'owner-a';
    const owner = accountId(uid);
    const auth = user(uid);
    assert.throws(() => service.authorizeBackup(user('owner-b')), isCode('permission-denied'));
    purchases.set(token(1), subscription({ product: cloudOffer(100), state: 'PENDING' }));
    purchases.set(token(2), subscription({ product: { ...cloudOffer(100), basePlanId: 'unknown' } }));
    purchases.set(token(3), subscription({ product: cloudOffer(10), testPurchase: null }));
    purchases.set(token(4), subscription({ product: cloudOffer(50, 'annual') }));
    records.set(`gallipickProductionLicenseBackupAccounts/${owner}`, { allocatedBytes: 12 });
    records.set(`gallipickProductionBackupAccounts/${owner}`, { allocatedBytes: 34 });
    let testPlan = await verify(service, uid, token(1));
    assert.equal(testPlan.testPurchasesOnly, true);
    assert.equal(testPlan.quotaBytes, 0);
    await assert.rejects(verify(service, uid, token(2)), isCode('failed-precondition'));
    await assert.rejects(verify(service, uid, token(3)), isCode('permission-denied'));
    await assert.rejects(verify(paid, uid, token(4)), isCode('permission-denied'));
    testPlan = await verify(service, uid, token(4));
    assert.equal(testPlan.quotaBytes, 50_000_000_000);
    assert.equal(testPlan.usedBytes, 12);
    assert.equal((await paid.getPlan(auth)).quotaBytes, 0);
    assert.equal((await paid.getPlan(auth)).usedBytes, 34);
    assert.equal((await verify(paid, uid, token(3))).quotaBytes, 10_000_000_000);
    assert.equal((await service.getPlan(auth)).quotaBytes, 50_000_000_000);
    assert.equal(JSON.stringify([...records]).includes(token(4)), false);
});

test('deferred Play changes preserve the old verified tier until the replacement becomes effective', async () => {
    for (const [previousGb, replacementGb] of [[10, 100], [100, 10]]) {
        const { service, purchases, acknowledged, setTime } = createHarness({ settings: licenseCloud });
        const uid = 'owner-a';
        const auth = user(uid);
        const previous = subscription({ product: cloudOffer(previousGb), expires: now + 20_000 });
        const replacement = subscription({ product: cloudOffer(replacementGb, 'annual'), linkedPurchaseToken: token(1),
            expires: now + 100_000 });
        const oldItem = previous.lineItems[0];
        const futureItem = replacement.lineItems[0];
        purchases.set(token(1), previous);
        await verify(service, uid, token(1));
        purchases.set(token(2), { ...replacement, acknowledgementState: 'ACKNOWLEDGEMENT_STATE_PENDING', lineItems: [
            { ...oldItem, autoRenewingPlan: { autoRenewEnabled: false },
                deferredItemReplacement: { productId: futureItem.productId } },
            { ...futureItem, expiryTime: undefined, autoRenewingPlan: undefined },
        ] });
        assert.equal(await service.reconcileNotification(renewalEvent(token(2))), true);
        assert.deepEqual(acknowledged, [[token(2), futureItem.productId]]);
        assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);
        assert.equal((await service.getPlan(auth)).quotaBytes, previousGb * 1_000_000_000);
        assert.equal((await service.getPlan(auth)).activeBasePlanId, 'monthly');
        assert.deepEqual((await service.getPlan(auth)).scheduledReplacement, {
            productId: futureItem.productId, basePlanId: 'annual', effectiveAtMs: now + 20_000,
        });
        assert.equal((await verify(service, uid, token(2))).replacementSourceAllowed, false);
        setTime(now + 20_000);
        assert.equal((await service.getPlan(auth)).quotaBytes, 0);
        assert.equal((await service.getPlan(auth)).scheduledReplacement, null);
        purchases.set(token(2), { ...replacement, lineItems: [oldItem, futureItem] });
        assert.equal(await service.reconcileNotification(renewalEvent(token(2))), true);
        assert.equal((await service.getPlan(auth)).quotaBytes, replacementGb * 1_000_000_000);
        assert.equal((await service.getPlan(auth)).activeBasePlanId, 'annual');
        assert.equal((await verify(service, uid, token(1))).quotaBytes, replacementGb * 1_000_000_000);
        purchases.set(token(2), { ...replacement, subscriptionState: 'SUBSCRIPTION_STATE_ON_HOLD',
            lineItems: [oldItem, futureItem] });
        assert.equal(await service.reconcileNotification(renewalEvent(token(2))), true);
        assert.equal((await service.getPlan(auth)).quotaBytes, 0);
    }
});

test('unrecognized multi-item replacements cannot acknowledge or replace the original purchase', async () => {
    const { service, purchases, acknowledged } = createHarness({ settings: licenseCloud });
    const previous = subscription({ product: cloudOffer(10) });
    const replacement = subscription({ product: cloudOffer(100, 'annual'), linkedPurchaseToken: token(1), acknowledged: false });
    purchases.set(token(1), previous);
    await verify(service, 'owner-a', token(1));
    purchases.set(token(2), { ...replacement, lineItems: [...previous.lineItems, ...replacement.lineItems] });
    await assert.rejects(verify(service, 'owner-a', token(2)), isCode('failed-precondition'));
    assert.equal((await verify(service, 'owner-a', token(1))).quotaBytes, 10_000_000_000);
    assert.deepEqual(acknowledged, []);
});

test('production billing activation is project scoped with no active Cloud products', async () => {
    assert.equal(productionBillingSettings(PRODUCTION_PROJECT, {}).enabled, false);
    assert.equal(productionBillingSettings('gallipick-dev', productionEnv('live')).enabled, false);
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, productionEnv('invalid')), isCode('failed-precondition'));
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test')), isCode('failed-precondition'));
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, productionEnv('live', 'owner-a')), isCode('failed-precondition'));
    assert.deepEqual(live.products, ['monthly', 'annual'].map(basePlanId => ({ productId, basePlanId,
        kind: 'AD_FREE', quotaBytes: 0 })));
    const { service, db } = createHarness({ settings: live });
    const plan = await service.getPlan(user('owner-a'));
    assert.deepEqual(plan.products, live.products);
    assert.equal(plan.obfuscatedAccountId, accountId('owner-a'));
    assert.equal(plan.activeProductId, null);
    assert.equal(plan.adFreeProductId, null);
    assert.equal(plan.uploadAllowed, false);
    assert.equal(await db.runTransaction(transaction => service.uploadQuota(transaction, accountId('owner-a'), 60)), 0);
});

test('license-test entitlements cannot grant live benefits and paid receipts are rejected in that mode', async () => {
    const { service, serviceFor, purchases } = createHarness({ settings: license });
    const paid = serviceFor(live);
    purchases.set(token(1), subscription({ product: monthly }));
    purchases.set(token(2), subscription({ product: annual, testPurchase: null }));
    await assert.rejects(service.getPlan(user('owner-b')), isCode('permission-denied'));
    await assert.rejects(verify(service, 'owner-a', token(2)), isCode('permission-denied'));
    await assert.rejects(verify(paid, 'owner-a', token(1)), isCode('permission-denied'));
    assert.equal((await verify(service, 'owner-a', token(1))).adFreeProductId, productId);
    assert.equal((await paid.getPlan(user('owner-a'))).adFreeProductId, null);
    assert.equal((await verify(paid, 'owner-a', token(2))).adFreeProductId, productId);
});

test('annual production purchase verification grants no backup and is acknowledged without storing raw tokens', async () => {
    const { service, purchases, acknowledged, records } = createHarness({ settings: live });
    purchases.set(token(1), subscription({ product: annual, acknowledged: false, testPurchase: null, expires: now + 555_000 }));
    purchases.set(token(2), subscription({ product: products[0], testPurchase: null }));
    await assert.rejects(verify(service, 'owner-b', token(1)), isCode('permission-denied'));
    await assert.rejects(verify(service, 'owner-a', token(2)), isCode('failed-precondition'));
    const verified = await verify(service, 'owner-a', token(1));
    assert.equal(verified.adFreeProductId, productId);
    assert.equal(verified.adFreeExpiresAtMs, now + 555_000);
    assert.equal(verified.activeProductId, null);
    assert.equal(verified.expiresAtMs, null);
    assert.equal(verified.quotaBytes, 0);
    assert.equal(verified.uploadAllowed, false);
    assert.deepEqual(acknowledged, [[token(1), productId]]);
    assert.equal(JSON.stringify([...records]).includes(token(1)), false);
});

test('a production replacement can restore from a verified prior binding with no external account identifier', async () => {
    const { service, purchases } = createHarness({ settings: live });
    purchases.set(token(1), subscription({ product: monthly, testPurchase: null }));
    purchases.set(token(2), { ...subscription({ product: annual, testPurchase: null, linkedPurchaseToken: token(1) }),
        externalAccountIdentifiers: undefined });
    await assert.rejects(verify(service, 'owner-a', token(2)), isCode('permission-denied'));
    await verify(service, 'owner-a', token(1));
    await assert.rejects(verify(service, 'owner-b', token(2)), isCode('permission-denied'));
    assert.equal(await service.reconcileNotification(renewalEvent(token(2))), true);
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);
    assert.equal((await verify(service, 'owner-a', token(2))).adFreeProductId, productId);
});

test('production notifications recheck canonical billing state without binding previously unverified purchases', async () => {
    const { service, purchases, acknowledged } = createHarness({ settings: live });
    purchases.set(token(1), subscription({ product: monthly, testPurchase: null, acknowledged: false }));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);
    await verify(service, 'owner-a', token(1));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);
    assert.deepEqual(acknowledged, [[token(1), productId]]);
    purchases.set(token(1), subscription({ product: monthly, testPurchase: null, state: 'ON_HOLD' }));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);
    assert.equal((await service.getPlan(user('owner-a'))).adFreeProductId, null);
});

const purchasedEvent = purchaseToken => ({ packageName: 'com.hebi.gallipick',
    subscriptionNotification: { purchaseToken, notificationType: 4 } });

function firstCheckoutReceipt({ checkoutIntentId, product = cloudOffer(10), startsAt = now + 500,
    uid = 'owner-a', testPurchase = null } = {}) {
    const receipt = subscription({ uid, product, testPurchase, startTime: new Date(startsAt).toISOString() });
    receipt.externalAccountIdentifiers.obfuscatedExternalProfileId = checkoutIntentId;
    return receipt;
}

test('Play recovers a prepared first checkout after app exit and consumes its one-time intent', async () => {
    const { service, serviceFor, purchases, setTime, records } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const product = cloudOffer(10);
    const { checkoutIntentId, expiresAtMs } = await service.prepareFirstCheckoutIntent(auth, product);
    assert.match(checkoutIntentId, /^[A-Za-z0-9_-]{32}$/);
    assert.ok(expiresAtMs > now);
    purchases.set(token(1), firstCheckoutReceipt({ checkoutIntentId }));
    setTime(now + 1000);
    const afterAppExit = serviceFor(liveCloud);
    assert.equal(await afterAppExit.reconcileNotification(purchasedEvent(token(1))), true);
    assert.equal((await afterAppExit.getPlan(auth)).activeProductId, product.productId);
    assert.equal((await afterAppExit.getPlan(auth)).quotaBytes, 10_000_000_000);
    await assert.rejects(service.prepareFirstCheckoutIntent(auth, product), isCode('failed-precondition'));

    purchases.set(token(2), firstCheckoutReceipt({ checkoutIntentId }));
    assert.equal(await afterAppExit.reconcileNotification(purchasedEvent(token(2))), false);
    assert.equal([...records.keys()].filter(path => path.includes('BillingTokens/')).length, 1);
    assert.equal(JSON.stringify([...records]).includes(token(1)), false);
});

test('a second device with a different selection does not displace a valid first checkout', async () => {
    const { service, serviceFor, purchases, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const first = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    const secondDevice = serviceFor(liveCloud);
    const second = await secondDevice.prepareFirstCheckoutIntent(auth, cloudOffer(50));
    assert.ok(first.checkoutIntentId !== second.checkoutIntentId, 'different selections have different checkout IDs');
    const reused = await secondDevice.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    assert.ok(reused.checkoutIntentId === first.checkoutIntentId, 'the same selection retains its checkout ID');
    assert.equal(reused.expiresAtMs, first.expiresAtMs);

    purchases.set(token(1), firstCheckoutReceipt(first));
    purchases.set(token(2), firstCheckoutReceipt({ ...second, product: cloudOffer(50) }));
    setTime(now + 1000);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), true);
    assert.equal((await service.getPlan(auth)).activeProductId, 'gallipick_cloud_10gb');
    assert.equal(await service.reconcileNotification(purchasedEvent(token(2))), true);
    assert.equal((await service.getPlan(auth)).activeProductId, 'gallipick_cloud_50gb');
});

test('first checkout intents cap concurrent selections and reclaim slots when they expire', async () => {
    const { service, purchases, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const first = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    setTime(now + 1000);
    await service.prepareFirstCheckoutIntent(auth, cloudOffer(50));
    await service.prepareFirstCheckoutIntent(auth, cloudOffer(100));
    await service.prepareFirstCheckoutIntent(auth, monthly);
    await assert.rejects(service.prepareFirstCheckoutIntent(auth, annual), isCode('resource-exhausted'));
    const reused = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    assert.ok(reused.checkoutIntentId === first.checkoutIntentId, 'a full account can reuse an existing selection');
    assert.equal(reused.expiresAtMs, first.expiresAtMs);

    setTime(first.expiresAtMs);
    await service.prepareFirstCheckoutIntent(auth, annual);
    purchases.set(token(1), firstCheckoutReceipt(first));
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    await assert.rejects(service.prepareFirstCheckoutIntent(auth, cloudOffer(10)), isCode('resource-exhausted'));
});

const hour = 60 * 60 * 1000;

function delayedReceipt(checkout, startsAt) {
    const purchase = firstCheckoutReceipt({ ...checkout, startsAt });
    purchase.lineItems[0].expiryTime = new Date(now + 30 * 24 * hour).toISOString();
    purchase.acknowledgementState = 'ACKNOWLEDGEMENT_STATE_PENDING';
    return purchase;
}

test('an on-time first purchase survives a later checkout and unrelated reconciliation until its delayed RTDN', async () => {
    const { service, purchases, acknowledged, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const first = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    const startedAt = first.expiresAtMs - 1;
    purchases.set(token(1), delayedReceipt(first, startedAt));
    setTime(first.expiresAtMs);
    const second = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    assert.notEqual(second.checkoutIntentId, first.checkoutIntentId);
    purchases.set(token(2), subscription({ product: cloudOffer(50), state: 'EXPIRED', testPurchase: null }));
    await verify(service, 'owner-a', token(2));
    setTime(startedAt + 72 * hour - 1);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), true);
    assert.equal((await service.getPlan(auth)).quotaBytes, 10_000_000_000);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), true);
    assert.deepEqual(acknowledged, [[token(1), 'gallipick_cloud_10gb']]);
    purchases.set(token(3), delayedReceipt(first, startedAt));
    assert.equal(await service.reconcileNotification(purchasedEvent(token(3))), false);
});

test('delayed recovery never extends checkout validity or accepts a purchase aged 72 hours', async () => {
    const { service, purchases, acknowledged, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const first = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    setTime(first.expiresAtMs + hour);
    for (const startsAt of [now - 1, first.expiresAtMs, first.expiresAtMs + 1]) {
        purchases.set(token(1), delayedReceipt(first, startsAt));
        assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    }
    purchases.set(token(1), delayedReceipt(first, now));
    setTime(now + 72 * hour);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    assert.equal((await service.getPlan(auth)).quotaBytes, 0);
    assert.deepEqual(acknowledged, []);
});

test('a delayed RTDN must still refer to the same checkout on the second Play lookup', async () => {
    const { service, purchases, acknowledged, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const first = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    setTime(first.expiresAtMs);
    const second = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    setTime(now + hour);
    let reads = 0;
    purchases.set(token(1), () => ++reads === 1 ? delayedReceipt(first, now) : delayedReceipt(second, first.expiresAtMs));
    await assert.rejects(service.reconcileNotification(purchasedEvent(token(1))), isCode('failed-precondition'));
    assert.equal((await service.getPlan(auth)).quotaBytes, 0);
    assert.deepEqual(acknowledged, []);
});

test('a legacy singular checkout intent remains usable after a different selection is prepared', async () => {
    const { service, purchases, records, setTime } = createHarness({ settings: liveCloud });
    const uid = 'owner-a';
    const auth = user(uid);
    const { productId, basePlanId } = cloudOffer(10);
    const checkoutIntentId = 'a'.repeat(32);
    records.set(`gallipickProductionBillingAccounts/${accountId(uid)}`, { revision: 0, entitlements: {},
        checkoutIntent: { id: checkoutIntentId, productId, basePlanId, mode: 'live', licenseEmailHash: null,
            createdAtMs: now, expiresAtMs: now + 30 * 60_000 } });
    await service.prepareFirstCheckoutIntent(auth, cloudOffer(50));
    purchases.set(token(1), firstCheckoutReceipt({ checkoutIntentId }));
    setTime(now + 1000);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), true);
    assert.equal((await service.getPlan(auth)).activeProductId, productId);
});

test('only canonical first-purchase receipts matching the intent owner, catalog, profile and time are recovered', async () => {
    const { service, purchases, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const product = cloudOffer(10);
    const unbound = checkoutIntentId => firstCheckoutReceipt({ checkoutIntentId });
    setTime(now + 1000);
    purchases.set(token(1), unbound('a'.repeat(32)));
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    const { checkoutIntentId, expiresAtMs } = await service.prepareFirstCheckoutIntent(auth, product);
    setTime(now + 3000);
    const options = { checkoutIntentId, startsAt: now + 2000 };
    const mismatches = [
        { ...options, checkoutIntentId: undefined },
        { ...options, checkoutIntentId: 'b'.repeat(32) },
        { ...options, uid: 'owner-b' },
        { ...options, testPurchase: {} },
        { ...options, product: cloudOffer(50) },
        { ...options, product: cloudOffer(10, 'annual') },
        { ...options, startsAt: now + 999 },
        { ...options, startsAt: now + 30_000 },
    ];
    for (const mismatch of mismatches) {
        purchases.set(token(1), firstCheckoutReceipt(mismatch));
        assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    }
    purchases.set(token(1), { ...firstCheckoutReceipt(options), outOfAppPurchaseContext: {} });
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    purchases.set(token(1), firstCheckoutReceipt(options));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);
    setTime(expiresAtMs);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), false);
    assert.equal((await service.getPlan(auth)).activeProductId, null);
});

test('a checkout receipt must still match when Play is re-read for the billing transaction', async () => {
    const { service, purchases, setTime } = createHarness({ settings: liveCloud });
    const auth = user('owner-a');
    const { checkoutIntentId } = await service.prepareFirstCheckoutIntent(auth, cloudOffer(10));
    const good = firstCheckoutReceipt({ checkoutIntentId });
    const changed = firstCheckoutReceipt({ checkoutIntentId, product: cloudOffer(50) });
    let reads = 0;
    purchases.set(token(1), () => ++reads === 1 ? good : changed);
    setTime(now + 1000);
    await assert.rejects(service.reconcileNotification(purchasedEvent(token(1))), isCode('failed-precondition'));
    assert.equal((await service.getPlan(auth)).activeProductId, null);
    purchases.set(token(1), good);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), true);
});

async function expiredCloudForResubscribe({ settings = liveCloud, auth = user('owner-a'), acknowledge } = {}) {
    const harness = createHarness({ settings, acknowledge });
    const { service, purchases, setTime } = harness;
    const testPurchase = settings.mode === 'license-test' ? {} : null;
    const product = cloudOffer(10);
    const previous = subscription({ uid: auth.uid, product, testPurchase, expires: now + 1000 });
    purchases.set(token(1), previous);
    await service.verify(auth, { purchaseToken: token(1) });
    setTime(now + 3000);
    previous.subscriptionState = 'SUBSCRIPTION_STATE_EXPIRED';
    await service.reconcileNotification(renewalEvent(token(1)));
    // The expired token identifies the former owner locally, even if Play no longer serves it.
    purchases.set(token(1), () => { throw new Error('Expired Play receipts must not be fetched'); });
    const purchase = subscription({ uid: auth.uid, product, testPurchase, acknowledged: false,
        startTime: new Date(now + 2000).toISOString(), expires: now + 24 * hour });
    purchase.outOfAppPurchaseContext = {
        expiredPurchaseToken: token(1), expiredExternalAccountIdentifiers: previous.externalAccountIdentifiers,
    };
    purchase.externalAccountIdentifiers = undefined;
    purchases.set(token(2), purchase);
    return { ...harness, purchase, auth };
}

test('Play Store resubscription after expiry restores the bound owner and subsequent renewals without a checkout', async () => {
    const { service, purchase, auth, acknowledged, records } = await expiredCloudForResubscribe();
    assert.equal((await service.getPlan(auth)).quotaBytes, 0);
    assert.equal(await service.reconcileNotification(renewalEvent(token(2))), false);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(2))), true);
    assert.equal((await service.getPlan(auth)).quotaBytes, 10_000_000_000);
    assert.equal((await service.getPlan(user('owner-b'))).quotaBytes, 0);
    purchase.outOfAppPurchaseContext = undefined;
    assert.equal(await service.reconcileNotification(purchasedEvent(token(2))), true);
    purchase.lineItems[0].expiryTime = new Date(now + 48 * hour).toISOString();
    assert.equal(await service.reconcileNotification(renewalEvent(token(2))), true);
    assert.equal((await service.getPlan(auth)).expiresAtMs, now + 48 * hour);
    assert.deepEqual(acknowledged, [[token(2), 'gallipick_cloud_10gb']]);
    assert.equal([1, 2].some(i => JSON.stringify([...records]).includes(token(i))), false);
});

test('a signed-in Play Store resubscription requires the previous token owner even when an external ID is present', async () => {
    const { service, purchase, acknowledged } = await expiredCloudForResubscribe();
    purchase.outOfAppPurchaseContext.expiredExternalAccountIdentifiers = undefined;
    purchase.externalAccountIdentifiers = { obfuscatedExternalAccountId: accountId('owner-b') };
    await assert.rejects(verify(service, 'owner-b', token(2)), isCode('permission-denied'));
    purchase.externalAccountIdentifiers = undefined;
    assert.equal((await verify(service, 'owner-a', token(2))).quotaBytes, 10_000_000_000);
    assert.equal(acknowledged.length, 1);
});

test('Play Store resubscription rejects contradictory owners, unverified history, invalid dates and unavailable products', async () => {
    const { service, purchase, purchases, auth, records, acknowledged } = await expiredCloudForResubscribe();
    const oldPath = `gallipickProductionBillingTokens/${accountId(token(1))}`;
    const oldBinding = records.get(oldPath);
    const context = purchase.outOfAppPurchaseContext;
    const line = purchase.lineItems[0];
    const wrongOwner = { obfuscatedExternalAccountId: accountId('owner-b') };
    for (const changes of [
        { outOfAppPurchaseContext: { ...context, expiredPurchaseToken: token(3) } },
        { outOfAppPurchaseContext: { ...context, expiredExternalAccountIdentifiers: wrongOwner } },
        { externalAccountIdentifiers: wrongOwner },
        { linkedPurchaseToken: token(1) },
        { startTime: new Date(now + 999).toISOString() },
        { startTime: new Date(now + 3001).toISOString() },
        { startTime: undefined },
        { testPurchase: {} },
        { subscriptionState: 'SUBSCRIPTION_STATE_ON_HOLD' },
        { lineItems: [{ ...line, productId: cloudOffer(50).productId }] },
        { lineItems: [{ ...line, offerDetails: { basePlanId: 'annual' } }] },
    ]) {
        purchases.set(token(2), { ...purchase, ...changes });
        assert.equal(await service.reconcileNotification(purchasedEvent(token(2))), false);
    }
    purchases.set(token(2), purchase);
    for (const changes of [{ invalidated: true }, { retiredBy: accountId(token(3)) }, { owner: wrongOwner.obfuscatedExternalAccountId }]) {
        records.set(oldPath, { ...oldBinding, ...changes });
        assert.equal(await service.reconcileNotification(purchasedEvent(token(2))), false);
    }
    assert.equal((await service.getPlan(auth)).quotaBytes, 0);
    assert.deepEqual(acknowledged, []);
});

test('Play Store resubscription requires consistent evidence that the previous paid period ended', async () => {
    const { service, auth, records, acknowledged } = await expiredCloudForResubscribe();
    const account = records.get(`gallipickProductionBillingAccounts/${accountId(auth.uid)}`);
    const history = account.cloudLifecycle;
    const event = purchasedEvent(token(2));
    for (const changes of [{ tokenHash: accountId(token(3)) }, { expiresAtMs: now + hour },
        { recoveryAllowed: false }, { deletionRequestedAtMs: now }, { checkedAtMs: undefined }]) {
        account.cloudLifecycle = { ...history, ...changes };
        assert.equal(await service.reconcileNotification(event), false);
    }
    account.cloudLifecycle = history;
    account.entitlements[history.tokenHash] = { ...cloudOffer(10), expiresAtMs: now + hour, checkedAtMs: now };
    assert.equal(await service.reconcileNotification(event), false);
    assert.equal((await service.getPlan(auth)).expiresAtMs, now + hour);
    assert.deepEqual(acknowledged, []);
});

test('Play Store resubscription after Cloud data removal preserves the fresh upload consent requirement', async () => {
    const { service, auth, records } = await expiredCloudForResubscribe({ settings: guardedLiveCloud });
    records.set(`gallipickAccountExitRequests/${accountId(auth.uid)}`, { scope: 'CLOUD', status: 'COMPLETED' });
    assert.equal(await service.reconcileNotification(purchasedEvent(token(2))), true);
    const plan = await service.getPlan(auth);
    assert.equal(plan.quotaBytes, 10_000_000_000);
    assert.equal(plan.cloudUploadReactivationRequired, true);
    assert.equal(plan.uploadAllowed, false);
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));
});

test('Play Store resubscription rechecks account exit, token history and the Play response at commit', async () => {
    for (const invalidate of [
        (records, receipt) => { receipt.outOfAppPurchaseContext = undefined; },
        (records, receipt) => { receipt.startTime = new Date(now + 2500).toISOString(); },
        records => { records.get(`gallipickProductionBillingTokens/${accountId(token(1))}`).invalidated = true; },
        records => { records.set(`gallipickAccountExitRequests/${accountId('owner-a')}`, { scope: 'ACCOUNT', status: 'COMPLETED' }); },
        records => { records.set(`gallipickAccountExitRequests/${accountId('owner-a')}`, { scope: 'CLOUD', status: 'RUNNING' }); },
    ]) {
        const { service, purchase, purchases, auth, records, acknowledged } = await expiredCloudForResubscribe();
        let reads = 0;
        purchases.set(token(2), () => {
            if (++reads === 2) invalidate(records, purchase);
            return purchase;
        });
        await assert.rejects(service.reconcileNotification(purchasedEvent(token(2))),
            error => error instanceof BackupError && ['failed-precondition', 'permission-denied'].includes(error.code));
        assert.equal((await service.getPlan(auth)).quotaBytes, 0);
        assert.deepEqual(acknowledged, []);
    }
});

test('Play Store resubscription retries an unacknowledged grant only in the original authorized license ledger', async () => {
    const profiles = productionBillingProfiles(PRODUCTION_PROJECT, ownerTestCloudEnv);
    const auth = googleAccountWithEmail('owner-tester', ownerTestEmail);
    let attempts = 0;
    const { service, serviceFor } = await expiredCloudForResubscribe({ settings: profiles.ownerTest, auth,
        acknowledge: async () => { if (++attempts === 1) throw new Error('Temporary failure'); } });
    const event = purchasedEvent(token(2));
    assert.equal(await serviceFor(profiles.primary).reconcileNotification(event), false);
    assert.equal(await serviceFor(licenseCloud).reconcileNotification(event), false);
    await assert.rejects(service.reconcileNotification(event), isCode('unavailable'));
    assert.equal((await service.getPlan(auth)).quotaBytes, 10_000_000_000);
    assert.equal(await service.reconcileNotification(event), true);
    assert.equal(attempts, 2);
    assert.equal((await serviceFor(profiles.primary).getPlan(auth)).quotaBytes, 0);
});

test('first checkout records verified license scope without retrieving or storing a raw email', async () => {
    const email = 'intent-tester@example.com';
    const uid = 'email-license-tester';
    const settings = productionBillingSettings(PRODUCTION_PROJECT, { ...cloudEnv('license-test'),
        GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS: email });
    const { service, serviceFor, purchases, setTime, records } = createHarness({ settings });
    const auth = { uid, token: { email, email_verified: true, firebase: { sign_in_provider: 'google.com' } } };
    const product = cloudOffer(10);
    await assert.rejects(service.prepareFirstCheckoutIntent({ ...auth, token: { ...auth.token, email_verified: false } }, product),
        isCode('permission-denied'));
    const { checkoutIntentId } = await service.prepareFirstCheckoutIntent(auth, product);
    purchases.set(token(1), firstCheckoutReceipt({ uid, checkoutIntentId, testPurchase: {} }));
    setTime(now + 1000);
    assert.equal(await serviceFor(licenseCloud).reconcileNotification(purchasedEvent(token(1))), false);
    assert.equal(await service.reconcileNotification(purchasedEvent(token(1))), true);
    assert.equal((await service.getPlan(auth)).activeProductId, product.productId);
    assert.equal(JSON.stringify([...records]).includes(email), false);
});

test('verified Google email can enroll a new UID only in the production license test environment', async () => {
    const email = 'cloud-tester@example.com';
    const settings = productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test', '', email));
    const { service, purchases } = createHarness({ settings });
    const uid = 'new-license-tester';
    function auth(provider, verified, firebaseEmail = email) {
        return { uid, token: { email: firebaseEmail, email_verified: verified, firebase: { sign_in_provider: provider } } };
    }
    const allowedAuth = auth('google.com', true, email.toUpperCase());
    const request = { purchaseToken: token(1), email };
    purchases.set(token(1), subscription({ uid, product: monthly }));
    await assert.rejects(service.getPlan(auth('google.com', false)), isCode('permission-denied'));
    await assert.rejects(service.getPlan(auth('password', true)), isCode('permission-denied'));
    await assert.rejects(service.verify(auth('google.com', true, 'another@example.com'), request), isCode('permission-denied'));
    assert.equal((await service.getPlan(allowedAuth)).obfuscatedAccountId, accountId(uid));
    assert.equal((await service.verify(allowedAuth, request)).adFreeProductId, productId);
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test', '', email.toUpperCase())),
        isCode('failed-precondition'));
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test', '', 'missing-domain')),
        isCode('failed-precondition'));
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, productionEnv('live', '', email)),
        isCode('failed-precondition'));
});

test('license RTDN refresh uses only a verified existing email binding and respects allowlist removal', async () => {
    const email = 'cloud-tester@example.com';
    const settings = productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test', '', email));
    const { service, serviceFor, purchases, records } = createHarness({ settings });
    const uid = 'new-license-tester';
    const auth = { uid, token: { email, email_verified: true, firebase: { sign_in_provider: 'google.com' } } };
    purchases.set(token(1), subscription({ uid, product: monthly }));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);
    await service.verify(auth, { purchaseToken: token(1) });
    assert.equal(JSON.stringify([...records]).includes(email), false);
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);

    purchases.set(token(2), { ...subscription({ product: annual, linkedPurchaseToken: token(1) }),
        externalAccountIdentifiers: undefined });
    assert.equal(await service.reconcileNotification(renewalEvent(token(2))), true);
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);

    const afterRemoval = serviceFor(productionBillingSettings(PRODUCTION_PROJECT, productionEnv('license-test', 'owner-a')));
    assert.equal(await afterRemoval.reconcileNotification(renewalEvent(token(2))), false);
    await assert.rejects(afterRemoval.getPlan(auth), isCode('permission-denied'));
});

const guardedLiveCloud = { ...liveCloud, retentionEnabled: true };
const guardedLicenseCloud = { ...licenseCloud, retentionEnabled: true };

test('production Cloud retention must be explicitly enabled and never opens dev or ad-free access', async () => {
    assert.equal(liveCloud.retentionEnabled, false);
    assert.equal(licenseCloud.retentionEnabled, false);
    assert.equal(productionBillingSettings(PRODUCTION_PROJECT, {
        ...cloudEnv('live'), GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED: 'true',
    }).retentionEnabled, true);
    assert.equal(productionBillingSettings('gallipick-dev', {
        ...cloudEnv('live'), GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED: 'true',
    }).enabled, false);
    const { service, purchases, records } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));
    purchases.set(token(1), subscription({ product: monthly, testPurchase: null }));
    await verify(service, 'owner-a', token(1));
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    assert.equal(records.get(`gallipickProductionBillingAccounts/${accountId('owner-a')}`).cloudLifecycle, undefined);
    await assert.rejects(service.requireCloudAccess(user('owner-b'), 'root'), isCode('invalid-argument'));
    const disabled = createHarness({ settings: liveCloud }).service;
    assert.equal(await disabled.requireCloudAccess(auth, 'read'), undefined);
});

test('Play-verified Cloud purchase keeps durable expiry and enforces seven-day read-only recovery', async () => {
    const { service, purchases, records, setTime } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    const expiry = now + 20_000;
    purchases.set(token(1), subscription({ product: cloudOffer(10), testPurchase: null, expires: expiry }));
    let plan = await verify(service, 'owner-a', token(1));
    assert.equal(plan.cloudLifecycleState, 'PAID');
    assert.equal(plan.cloudReadAllowed, true);
    assert.equal(plan.cloudRecoveryEndsAtMs, null);
    const record = records.get(`gallipickProductionBillingAccounts/${accountId('owner-a')}`);
    assert.deepEqual(Object.keys(record.cloudLifecycle).sort(),
        ['basePlanId', 'checkedAtMs', 'expiresAtMs', 'productId', 'recoveryAllowed', 'tokenHash'].sort());
    assert.equal(record.cloudLifecycle.expiresAtMs, expiry);
    assert.equal(record.cloudLifecycle.recoveryAllowed, true);
    assert.equal(JSON.stringify([...records]).includes(token(1)), false);
    assert.equal((await service.requireCloudAccess(auth, 'write')).state, 'PAID');

    setTime(expiry);
    plan = await service.getPlan(auth);
    assert.equal(plan.activeProductId, null);
    assert.equal(plan.cloudLifecycleState, 'READ_ONLY_RECOVERY');
    assert.equal(plan.cloudReadAllowed, true);
    assert.equal(plan.cloudRecoveryEndsAtMs, expiry + 7 * 86_400_000);
    assert.equal(plan.cloudDeletionDueAtMs, expiry + 14 * 86_400_000);
    assert.equal((await service.requireCloudAccess(auth, 'read')).state, 'READ_ONLY_RECOVERY');
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));

    setTime(expiry + 7 * 86_400_000);
    assert.equal((await service.getPlan(auth)).cloudLifecycleState, 'LOCKED_AWAITING_PURGE');
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    setTime(expiry + 14 * 86_400_000);
    assert.equal((await service.getPlan(auth)).cloudLifecycleState, 'PURGE_DUE');
    // This state is not a deletion worker and must not mutate any originals.
    assert.equal(record.cloudLifecycle.expiresAtMs, expiry);
});

test('Play RTDN renewal moves expiry forward and hold/revocation removes access without deleting data', async () => {
    const { service, purchases, setTime, records } = createHarness({ settings: guardedLicenseCloud });
    const auth = user('owner-a');
    const oldExpiry = now + 30_000;
    const renewal = now + 80 * 86_400_000;
    purchases.set(token(1), subscription({ product: cloudOffer(50), expires: oldExpiry }));
    await verify(service, 'owner-a', token(1));
    setTime(oldExpiry + 1000);
    assert.equal((await service.getPlan(auth)).cloudLifecycleState, 'READ_ONLY_RECOVERY');
    purchases.set(token(1), subscription({ product: cloudOffer(50), expires: renewal }));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);
    assert.equal((await service.getPlan(auth)).cloudLifecycleState, 'PAID');
    const accountPath = `gallipickProductionLicenseBillingAccounts/${accountId('owner-a')}`;
    assert.equal(records.get(accountPath).cloudLifecycle.expiresAtMs, renewal);
    assert.equal((await service.requireCloudAccess(auth, 'write')).state, 'PAID');

    purchases.set(token(1), subscription({ product: cloudOffer(50), expires: renewal, state: 'ON_HOLD' }));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);
    assert.equal((await service.getPlan(auth)).cloudLifecycleState, 'CLOUD_ACCESS_SUSPENDED');
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));

    purchases.set(token(1), () => { throw new BackupError('not-found', 'The purchase has been revoked.'); });
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), true);
    assert.equal(records.get(accountPath).cloudLifecycle.recoveryAllowed, false);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
});

test('Play revoke permanently blocks recovery from the affected Cloud token', async () => {
    const { service, purchases, setTime } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    const cloud = cloudOffer(50);
    const expiry = now + 20_000;
    const paid = { product: cloud, testPurchase: null, expires: expiry };
    purchases.set(token(1), subscription(paid));
    await verify(service, 'owner-a', token(1));
    purchases.set(token(2), subscription({ product: monthly, testPurchase: null, expires: expiry }));
    await verify(service, 'owner-a', token(2));
    setTime(now + 1000);
    purchases.set(token(1), subscription({ ...paid, state: 'EXPIRED', expires: now + 500 }));
    const notify = notificationType => service.reconcileNotification({ packageName: 'com.hebi.gallipick',
        subscriptionNotification: { purchaseToken: token(1), notificationType } });
    assert.equal(await notify(12), true);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));
    assert.equal((await service.getPlan(auth)).cloudRecoveryEndsAtMs, null);
    assert.equal((await service.getPlan(auth)).adFreeProductId, monthly.productId);

    await notify(13);
    purchases.set(token(1), subscription(paid));
    await verify(service, 'owner-a', token(1));
    const plan = await service.getPlan(auth);
    assert.equal(plan.activeProductId, null);
    assert.equal(plan.adFreeProductId, monthly.productId);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
});

test('a first-seen expired Cloud receipt never creates a new recovery window', async () => {
    const { service, purchases, setTime } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    const expiry = now + 1000;
    setTime(expiry + 1000);
    purchases.set(token(1), subscription({ product: cloudOffer(10), testPurchase: null,
        state: 'EXPIRED', expires: expiry }));
    const plan = await verify(service, 'owner-a', token(1));
    assert.equal(plan.cloudLifecycleState, 'NO_VERIFIED_CLOUD_EXPIRY');
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
});

test('a voided historical order preserves current benefits and never erases normal recovery', async () => {
    const { service, purchases, setTime } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    const cloud = cloudOffer(10);
    const orderId = 'GPA.1111-2222-3333-44444..1';
    const historicalOrder = 'GPA.1111-2222-3333-44444..0';
    const expiry = now + 20_000;
    const receipt = (state = 'ACTIVE') => {
        const result = subscription({ product: cloud, testPurchase: null, expires: expiry, state });
        result.lineItems[0].latestSuccessfulOrderId = orderId;
        return result;
    };
    const notify = voidedOrder => service.reconcileNotification({ packageName: 'com.hebi.gallipick',
        voidedPurchaseNotification: { purchaseToken: token(1), orderId: voidedOrder, productType: 1, refundType: 1 } });
    purchases.set(token(1), receipt());
    await verify(service, 'owner-a', token(1));
    await notify(historicalOrder);
    assert.equal((await service.requireCloudAccess(auth, 'write')).state, 'PAID');

    setTime(expiry + 1000);
    purchases.set(token(1), receipt('EXPIRED'));
    await notify(historicalOrder);
    assert.equal((await service.requireCloudAccess(auth, 'read')).state, 'READ_ONLY_RECOVERY');
    await notify(orderId);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
});

test('bounded Play catch-up reconciles a missed revoke and preserves an active renewal', async () => {
    const { service, purchases, setTime, acknowledged } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    const orderIds = ['GPA.1111-2222-3333-44444..1', 'GPA.5555-6666-7777-88888..1'];
    const results = [cloudOffer(10), monthly].map((product, index) => {
        const receipt = subscription({ product, testPurchase: null });
        receipt.lineItems[0].latestSuccessfulOrderId = orderIds[index];
        return receipt;
    });
    purchases.set(token(1), results[0]);
    purchases.set(token(2), results[1]);
    await verify(service, 'owner-a', token(1));
    await verify(service, 'owner-a', token(2));
    setTime(now + 1000);
    results[0].subscriptionState = 'SUBSCRIPTION_STATE_EXPIRED';
    results[0].lineItems[0].expiryTime = new Date(now + 500).toISOString();
    results[1].acknowledgementState = 'ACKNOWLEDGEMENT_STATE_PENDING';
    const entry = (purchaseToken, orderId) => ({ purchaseToken, orderId, voidedTimeMillis: String(now + 500) });
    const pages = [{ purchases: [entry(token(1), orderIds[0]), entry(token(2), 'invalid-order')], nextPageToken: 'second' },
        { purchases: [entry(token(2), 'GPA.5555-6666-7777-88888..0')] }];
    const play = { async listVoidedSubscriptions({ pageToken }) { return pages[Number(pageToken === 'second')]; } };
    const summary = await reconcileRecentVoidedSubscriptions({ play, billingServices: [service], nowMs: now + 1000 });
    assert.deepEqual(summary, { scanned: 3, reconciled: 2, failed: 0, saturated: false, retryNeeded: false });
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    assert.equal((await service.getPlan(auth)).adFreeProductId, monthly.productId);
    assert.deepEqual(acknowledged, []);
});

test('Play catch-up reports provider failures and unfinished pages without exposing provider data', async () => {
    const billingServices = [createHarness({ settings: guardedLiveCloud }).service];
    const failingPlay = { async listVoidedSubscriptions() { throw new Error('synthetic sensitive provider detail'); } };
    assert.deepEqual(await reconcileRecentVoidedSubscriptions({ play: failingPlay, billingServices, nowMs: now }),
        { scanned: 0, reconciled: 0, failed: 1, saturated: false, retryNeeded: true });
    const paginatedPlay = { async listVoidedSubscriptions() { return { purchases: [], nextPageToken: 'same-page' }; } };
    assert.deepEqual(await reconcileRecentVoidedSubscriptions({ play: paginatedPlay, billingServices,
        nowMs: now, maximumPages: 2 }),
        { scanned: 0, reconciled: 0, failed: 0, saturated: true, retryNeeded: true });
});

test('license-test and live Cloud access remain isolated, even for the same Firebase UID', async () => {
    const { service, purchases, serviceFor } = createHarness({ settings: guardedLicenseCloud });
    const paid = serviceFor(guardedLiveCloud);
    const auth = user('owner-a');
    purchases.set(token(1), subscription({ product: cloudOffer(10) }));
    assert.equal((await verify(service, 'owner-a', token(1))).cloudLifecycleState, 'PAID');
    assert.equal((await service.requireCloudAccess(auth, 'read')).state, 'PAID');
    await assert.rejects(paid.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    await assert.rejects(service.requireCloudAccess(user('owner-b'), 'read'), isCode('permission-denied'));
});

test('a server-marked account exit suppresses both normal and resumable upload privileges', async () => {
    const { service, purchases, records } = createHarness({ settings: guardedLiveCloud });
    const auth = user('owner-a');
    purchases.set(token(1), subscription({ product: cloudOffer(10), testPurchase: null }));
    await verify(service, 'owner-a', token(1));
    const accountPath = `gallipickProductionBillingAccounts/${accountId('owner-a')}`;
    const record = records.get(accountPath);
    record.cloudLifecycle = { ...record.cloudLifecycle, deletionRequestedAtMs: now };
    records.set(accountPath, record);
    const plan = await service.getPlan(auth);
    assert.equal(plan.cloudLifecycleState, 'ACCOUNT_DELETION_REQUESTED');
    assert.equal(plan.cloudReadAllowed, false);
    assert.equal(plan.uploadAllowed, false);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));
});

test('account exit stops RTDN entitlement refresh and paid Cloud quota even when retention flag is off', async () => {
    const { service, records, purchases, db } = createHarness({ settings: licenseCloud });
    const uid = 'owner-a';
    const owner = accountId(uid);
    const auth = user(uid);
    const cloud = cloudOffer(10);
    purchases.set(token(1), subscription({ product: cloud }));
    const initial = await verify(service, uid, token(1));
    assert.equal(initial.activeProductId, cloud.productId);
    const path = `gallipickProductionLicenseBillingAccounts/${owner}`;
    const previouslyVerified = structuredClone(records.get(path));
    records.set(`gallipickAccountExitRequests/${owner}`, { scope: 'ACCOUNT', status: 'REQUESTED' });
    const quota = await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000));
    assert.equal(quota, 0);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
    assert.equal(await service.reconcileNotification(renewalEvent(token(1))), false);
    assert.deepEqual(records.get(path), previouslyVerified);
});

test('completed Cloud-only deletion may resume paid usage, but completed account deletion remains blocked', async () => {
    const { service, records, purchases, db } = createHarness({ settings: licenseCloud });
    const uid = 'owner-a';
    const owner = accountId(uid);
    const auth = user(uid);
    purchases.set(token(1), subscription({ product: cloudOffer(10) }));
    await verify(service, uid, token(1));
    const exitPath = `gallipickAccountExitRequests/${owner}`;
    records.set(exitPath, { scope: 'CLOUD', status: 'COMPLETED' });
    assert.equal(await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000)), 0);
    await service.requireCloudAccess(auth, 'read');
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));
    assert.equal((await service.getPlan(auth)).uploadAllowed, false);
    assert.equal((await service.getPlan(auth)).cloudUploadReactivationRequired, true);
    records.set(exitPath, { scope: 'CLOUD', status: 'RESUMED' });
    assert.equal(await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000)), 10_000_000_000);
    await service.requireCloudAccess(auth, 'write');
    assert.equal((await service.getPlan(auth)).cloudUploadReactivationRequired, undefined);
    records.set(exitPath, { scope: 'ACCOUNT', status: 'COMPLETED' });
    assert.equal(await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000)), 0);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
});

test('opt-in manual Cloud grant works without a Play purchase and expires without changing billing tokens', async () => {
    const manualSettings = { ...liveCloud, manualGrantsEnabled: true, retentionEnabled: true };
    const { service, records, db, setTime } = createHarness({ settings: manualSettings });
    const owner = accountId('owner-a');
    const grantPath = `gallipickAdminManualGrants/live-${owner}`;
    const time = now;
    records.set(grantPath, {
        source: 'ADMIN_MANUAL', ownerId: owner, mode: 'live', status: 'ACTIVE',
        kind: 'CLOUD_10GB', issuedAtMs: time, expiresAtMs: time + 2 * 86_400_000, revision: 1,
    });
    const auth = user('owner-a');
    const plan = await service.getPlan(auth);
    assert.equal(plan.activeProductId, null);
    assert.equal(plan.adFreeProductId, null);
    assert.equal(plan.manualGrantKind, 'CLOUD_10GB');
    assert.equal(plan.manualGrantQuotaBytes, 10_000_000_000);
    assert.equal(plan.quotaBytes, 10_000_000_000);
    assert.equal(plan.uploadAllowed, true);
    assert.equal(plan.manualAdFreeExpiresAtMs, time + 2 * 86_400_000);
    assert.equal(await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000)),
        10_000_000_000);
    await service.requireCloudAccess(auth, 'write');
    await service.requireCloudAccess(auth, 'read');
    assert.equal(records.has(`gallipickProductionBillingAccounts/${owner}`), false);
    assert.equal(JSON.stringify([...records]).includes('purchase-token'), false);

    setTime(time + 2 * 86_400_000);
    const expired = await service.getPlan(auth);
    assert.equal(expired.manualGrantKind, undefined);
    assert.equal(expired.quotaBytes, 0);
    assert.equal(expired.uploadAllowed, false);
    await service.requireCloudAccess(auth, 'read');
    await assert.rejects(service.requireCloudAccess(auth, 'write'), isCode('permission-denied'));
    setTime(time + 9 * 86_400_000);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));

    records.get(grantPath).status = 'REVOKED';
    setTime(time + 86_400_000);
    assert.equal((await service.getPlan(auth)).quotaBytes, 0);
    await assert.rejects(service.requireCloudAccess(auth, 'read'), isCode('permission-denied'));
});

test('manual benefit and a genuine Play plan remain separate and never stack quotas', async () => {
    const { service, purchases, records, db } = createHarness({
        settings: { ...licenseCloud, manualGrantsEnabled: true, retentionEnabled: true },
    });
    const owner = accountId('owner-a');
    const grant = `gallipickAdminManualGrants/license-test-${owner}`;
    records.set(grant, {
        source: 'ADMIN_MANUAL', ownerId: owner, mode: 'license-test', status: 'ACTIVE',
        kind: 'CLOUD_10GB', issuedAtMs: now, expiresAtMs: now + 5 * 86_400_000, revision: 1,
    });
    purchases.set(token(1), subscription({ product: cloudOffer(50), expires: now + 20 * 86_400_000 }));
    const plan = await verify(service, 'owner-a', token(1));
    assert.equal(plan.quotaBytes, 50_000_000_000);
    assert.equal(plan.activeProductId, 'gallipick_cloud_50gb');
    assert.equal(plan.manualGrantKind, 'CLOUD_10GB');
    assert.equal(plan.manualGrantQuotaBytes, 10_000_000_000);
    assert.equal(await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000)),
        50_000_000_000);
    assert.equal((await service.getPlan(user('owner-a'))).activeProductId, 'gallipick_cloud_50gb');
    await assert.rejects(service.getPlan(user('owner-b')), isCode('permission-denied'));
});

test('standalone manual ad removal is not misrepresented as a Play subscription or Cloud quota', async () => {
    const { service, records, db } = createHarness({ settings: { ...liveCloud, manualGrantsEnabled: true } });
    const owner = accountId('owner-a');
    records.set(`gallipickAdminManualGrants/live-${owner}`, {
        source: 'ADMIN_MANUAL', ownerId: owner, mode: 'live', status: 'ACTIVE',
        kind: 'AD_FREE', issuedAtMs: now, expiresAtMs: now + 3 * 86_400_000, revision: 1,
    });
    const plan = await service.getPlan(user('owner-a'));
    assert.equal(plan.manualGrantKind, 'AD_FREE');
    assert.equal(plan.manualGrantQuotaBytes, 0);
    assert.equal(plan.manualAdFreeExpiresAtMs, now + 3 * 86_400_000);
    assert.equal(plan.activeProductId, null);
    assert.equal(plan.adFreeProductId, null);
    assert.equal(plan.quotaBytes, 0);
    assert.equal(plan.uploadAllowed, false);
    assert.equal(await db.runTransaction(tx => service.uploadQuota(tx, owner, 100_000_000_000)), 0);
});

test('manual grants are completely inert until explicitly enabled by the production rollout', async () => {
    const { service, records } = createHarness({ settings: liveCloud });
    const owner = accountId('owner-a');
    records.set(`gallipickAdminManualGrants/live-${owner}`, {
        source: 'ADMIN_MANUAL', ownerId: owner, mode: 'live', status: 'ACTIVE',
        kind: 'CLOUD_100GB', issuedAtMs: now, expiresAtMs: now + 5 * 86_400_000, revision: 1,
    });
    const plan = await service.getPlan(user('owner-a'));
    assert.equal(plan.quotaBytes, 0);
    assert.equal(plan.manualGrantKind, undefined);
    assert.equal(plan.uploadAllowed, false);
});

test('manual Cloud entitlement rollout requires retention enforcement to avoid unbounded recovery access', () => {
    const env = { ...cloudEnv('live'), GALLIPICK_PRODUCTION_MANUAL_GRANTS_ENABLED: 'true' };
    assert.throws(() => productionBillingSettings(PRODUCTION_PROJECT, env), isCode('failed-precondition'));
    const safe = productionBillingSettings(PRODUCTION_PROJECT, {
        ...env, GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED: 'true',
    });
    assert.equal(safe.manualGrantsEnabled, true);
    assert.equal(safe.retentionEnabled, true);
    const adOnly = productionBillingSettings(PRODUCTION_PROJECT, {
        ...productionEnv('live'), GALLIPICK_PRODUCTION_MANUAL_GRANTS_ENABLED: 'true',
    });
    assert.equal(adOnly.cloudEnabled, false);
    assert.equal(adOnly.manualGrantsEnabled, true);
});

test('GP-CHECKOUT-NEW-01: a newly authenticated live user sees the approved catalogue without a server allowlist', async () => {
    const uid = 'new-live-customer-without-test-allowlist';
    const { service, purchases, records } = createHarness({ settings: liveCloud });
    const account = user(uid);
    const firstPlan = await service.getPlan(account);
    assert.equal(firstPlan.enabled, true);
    assert.equal(firstPlan.obfuscatedAccountId, accountId(uid));
    assert.equal(firstPlan.testPurchasesOnly, false);
    assert.equal(firstPlan.activeProductId, null);
    assert.equal(firstPlan.adFreeProductId, null);
    assert.equal(firstPlan.quotaBytes, 0);
    assert.equal(firstPlan.usedBytes, 0);
    assert.equal(firstPlan.uploadAllowed, false);
    assert.equal(firstPlan.products.length, 5);
    assert.equal(firstPlan.legacyRecoveryProducts.length, 3);
    assert.equal(firstPlan.legacyRecoveryProducts.every(product =>
        product.kind === 'CLOUD' && product.basePlanId === 'annual'), true);
    assert.deepEqual(firstPlan.products.filter(product => product.kind === 'CLOUD').length, 3);
    assert.equal(records.has(`gallipickProductionBillingAccounts/${accountId(uid)}`), false,
        'Viewing the new-user catalogue must not grant a subscription');

    const advertised = productionBackupPlan(firstPlan, PRODUCTION_BACKUP_PROTOCOL_VERSION, {
        objectPrefix: PRODUCTION_BACKUP_PREFIXES.gallipickProductionBackup,
        maxOriginalBytes: liveCloud.maxOriginalBytes,
        uploadsPaused: false,
    });
    assert.equal(advertised.cloudCheckoutAllowed, true);
    assert.equal(advertised.backupAvailable, true);
    assert.deepEqual(advertised.products, firstPlan.products);
    assert.equal(advertised.uploadAllowed, false);

    // The only route from a simulated Play purchase to paid Cloud capacity is
    // Google Play receipt verification tied to the new Firebase account.
    const purchaseToken = token(11);
    purchases.set(purchaseToken, subscription({ uid, product: cloudOffer(10),
        testPurchase: null, expires: now + 7 * 86_400_000 }));
    const verified = await service.verify(account, { purchaseToken, cloudProtocolVersion: 1 });
    assert.equal(verified.activeProductId, 'gallipick_cloud_10gb');
    assert.equal(verified.quotaBytes, 10_000_000_000);
    assert.equal(verified.uploadAllowed, true);
    assert.equal(verified.adFreeProductId, null);
    assert.equal((await service.getPlan(user('other-new-customer'))).quotaBytes, 0);
    assert.equal(JSON.stringify([...records]).includes(purchaseToken), false);
});

test('GP-CHECKOUT-NEW-01: test allowlist and paused catalogue must never imply public Cloud checkout', async () => {
    const uid = 'new-customer-not-in-license-test';
    const testHarness = createHarness({ settings: licenseCloud });
    await assert.rejects(testHarness.service.getPlan(user(uid)), isCode('permission-denied'));
    await assert.rejects(testHarness.service.verify(user(uid), {
        purchaseToken: token(12), cloudProtocolVersion: 1,
    }), isCode('permission-denied'));

    const approved = await testHarness.service.getPlan(user('owner-a'));
    assert.equal(approved.testPurchasesOnly, true);
    assert.equal(approved.activeProductId, null);

    const adOnly = createHarness({ settings: live }).service;
    const initial = await adOnly.getPlan(user(uid));
    assert.equal(initial.enabled, true);
    assert.equal(initial.products.length, 2);
    assert.equal(initial.products.every(product => product.kind === 'AD_FREE'), true);
    assert.equal(initial.activeProductId, null);
    assert.equal(initial.quotaBytes, 0);
    const adOnlyCheckout = productionBackupPlan(initial, 1, undefined);
    assert.equal(adOnlyCheckout.cloudCheckoutAllowed, false);
    assert.equal(adOnlyCheckout.backupAvailable, false);
    assert.equal(adOnlyCheckout.products.every(product => product.kind === 'AD_FREE'), true);

    const cloudPlan = await createHarness({ settings: liveCloud }).service.getPlan(user(uid));
    const blocked = productionBackupPlan(cloudPlan, 1, {
        objectPrefix: PRODUCTION_BACKUP_PREFIXES.gallipickProductionBackup,
        maxOriginalBytes: liveCloud.maxOriginalBytes,
        uploadsPaused: true,
    });
    assert.equal(blocked.cloudCheckoutAllowed, false);
    assert.equal(blocked.uploadAllowed, false);
    assert.equal(blocked.products.length, 5);
    const incorrectProtocol = productionBackupPlan(cloudPlan, 0, {
        objectPrefix: PRODUCTION_BACKUP_PREFIXES.gallipickProductionBackup,
        maxOriginalBytes: liveCloud.maxOriginalBytes, uploadsPaused: false,
    });
    assert.equal(incorrectProtocol.cloudCheckoutAllowed, false);
    assert.equal(incorrectProtocol.products.filter(product => product.kind === 'CLOUD').length, 0);
});

test('GP-CHECKOUT-NEW-01: live checkout rejects license-test purchases and tokens for another account', async () => {
    const uid = 'another-new-customer';
    const { service, purchases } = createHarness({ settings: liveCloud });
    purchases.set(token(13), subscription({ uid, product: cloudOffer(10), testPurchase: {} }));
    purchases.set(token(14), subscription({ uid: 'another-owner', product: cloudOffer(10),
        testPurchase: null }));
    await assert.rejects(service.verify(user(uid), { purchaseToken: token(13),
        cloudProtocolVersion: 1 }), isCode('permission-denied'));
    await assert.rejects(service.verify(user(uid), { purchaseToken: token(14),
        cloudProtocolVersion: 1 }), isCode('permission-denied'));
    assert.equal((await service.getPlan(user(uid))).quotaBytes, 0);
});

test('current-sale Cloud is monthly only but standalone ad-free retains monthly and annual', async () => {
    const { service } = createHarness({ settings: liveCloud });
    const plan = await service.getPlan(user('new-live-monthly-only'));
    assert.deepEqual(plan.products.map(p => `${p.productId}:${p.basePlanId}`), [
        'gallipick_ad_free:monthly', 'gallipick_ad_free:annual',
        'gallipick_cloud_10gb:monthly', 'gallipick_cloud_50gb:monthly',
        'gallipick_cloud_100gb:monthly',
    ]);
    assert.equal(liveCloud.verificationProducts.length, 8);
    assert.equal(licenseCloud.products.filter(p => p.kind === 'CLOUD' && p.basePlanId === 'annual').length, 0);
});

test('Cloud-only sales advertise monthly Cloud while preserving historic standalone receipts', async () => {
    const settings = productionBillingSettings(PRODUCTION_PROJECT, {
        ...cloudEnv('live'), GALLIPICK_PRODUCTION_CLOUD_ONLY_SALES: 'true',
    });
    assert.deepEqual(settings.products.map(p => `${p.productId}:${p.basePlanId}`), [
        'gallipick_cloud_10gb:monthly', 'gallipick_cloud_50gb:monthly', 'gallipick_cloud_100gb:monthly',
    ]);
    const { service, purchases } = createHarness({ settings });
    const uid = 'existing-standalone-subscriber';
    const compatibilityPlan = await service.getPlan(user(uid));
    assert.deepEqual(compatibilityPlan.products.filter(product => product.kind === 'AD_FREE')
        .map(product => `${product.productId}:${product.basePlanId}`).sort(), [
        'gallipick_ad_free:annual', 'gallipick_ad_free:monthly',
    ], 'App v41 must recognize existing Play purchases before restoring them');
    purchases.set(token(60), subscription({ uid, product: annual, testPurchase: null,
        startTime: '2026-11-18T12:00:00Z' }));
    const restored = await verify(service, uid, token(60));
    assert.equal(restored.adFreeProductId, 'gallipick_ad_free');
    assert.equal(restored.adFreeBasePlanId, 'annual');
    assert.equal(restored.quotaBytes, 0);
});

const ownerTestEmail = 'owner-license-test@example.test';
const ownerTestCloudEnv = { ...cloudEnv('live'),
    GALLIPICK_PRODUCTION_BILLING_OWNER_TEST_EMAIL: ownerTestEmail,
    GALLIPICK_PRODUCTION_CLOUD_ONLY_SALES: 'true' };

function googleAccountWithEmail(uid, email, verified = true, provider = 'google.com') {
    return { uid, token: { email, email_verified: verified, firebase: { sign_in_provider: provider } } };
}

test('the owner test profile requires the exact verified Google account email', () => {
    const profiles = productionBillingProfiles(PRODUCTION_PROJECT, ownerTestCloudEnv);
    const profileFor = auth => productionBillingProfileForAccount(profiles, auth);
    assert.equal(profileFor(googleAccountWithEmail('owner-a', ownerTestEmail.toUpperCase())).mode, 'license-test');
    for (const auth of [
        googleAccountWithEmail('owner-a', ownerTestEmail, false),
        googleAccountWithEmail('owner-a', ownerTestEmail, true, 'password'),
        googleAccountWithEmail('owner-a', 'different-owner-license-test@example.test'),
        googleAccountWithEmail('', ownerTestEmail),
        user('owner-a'),
        null,
    ]) {
        assert.equal(profileFor(auth).mode, 'live');
    }
    assert.equal(profiles.primary.products.length, 3);
    assert.deepEqual(profiles.ownerTest.products, profiles.primary.products);
    assert.equal(productionBillingProfiles(PRODUCTION_PROJECT, cloudEnv('live')).ownerTest, null);
    assert.equal(productionBillingProfiles(PRODUCTION_PROJECT, cloudEnv('license-test', 'owner-a')).ownerTest, null);
});

test('owner test billing configuration permits one email in public live mode', () => {
    for (const env of [
        { ...ownerTestCloudEnv, GALLIPICK_PRODUCTION_BILLING_OWNER_TEST_EMAIL: `${ownerTestEmail},extra@example.test` },
        { ...ownerTestCloudEnv, GALLIPICK_PRODUCTION_BILLING_TEST_UIDS: 'owner-a' },
        { ...ownerTestCloudEnv, GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS: ownerTestEmail },
        { ...cloudEnv('license-test', 'owner-a'), GALLIPICK_PRODUCTION_BILLING_OWNER_TEST_EMAIL: ownerTestEmail },
    ]) {
        assert.throws(() => productionBillingProfiles(PRODUCTION_PROJECT, env), isCode('failed-precondition'));
    }
});

test('owner test receipts and public paid receipts keep separate entitlements and usage', async () => {
    const profiles = productionBillingProfiles(PRODUCTION_PROJECT, ownerTestCloudEnv);
    const { serviceFor, records, purchases } = createHarness();
    const serviceForAccount = auth => serviceFor(productionBillingProfileForAccount(profiles, auth));
    const owner = googleAccountWithEmail('owner-a', ownerTestEmail);
    const customer = googleAccountWithEmail('public-customer', 'public-customer@example.test');
    const ownerService = serviceForAccount(owner);
    const customerService = serviceForAccount(customer);
    const ownerHash = accountId(owner.uid);
    const customerHash = accountId(customer.uid);

    records.set(`gallipickProductionLicenseBackupAccounts/${ownerHash}`, { allocatedBytes: 12 });
    records.set(`gallipickProductionBackupAccounts/${ownerHash}`, { allocatedBytes: 99 });
    records.set(`gallipickProductionBackupAccounts/${customerHash}`, { allocatedBytes: 34 });
    purchases.set(token(61), subscription({ uid: owner.uid, product: cloudOffer(10) }));
    purchases.set(token(62), subscription({ uid: customer.uid, product: cloudOffer(50), testPurchase: null }));
    purchases.set(token(63), subscription({ uid: customer.uid, product: cloudOffer(10) }));
    purchases.set(token(64), subscription({ uid: owner.uid, product: cloudOffer(50), testPurchase: null }));
    const checkReceipt = (service, auth, id) => service.verify(auth, {
        purchaseToken: token(id), cloudProtocolVersion: PRODUCTION_BACKUP_PROTOCOL_VERSION,
    });

    await verify(serviceFor(licenseCloud), owner.uid, token(61));
    assert.equal((await ownerService.getPlan(owner)).quotaBytes, 10_000_000_000);
    const testPlan = await checkReceipt(ownerService, owner, 61);
    assert.equal(testPlan.testPurchasesOnly, true);
    assert.equal(testPlan.quotaBytes, 10_000_000_000);
    assert.equal(testPlan.usedBytes, 12);
    const livePlan = await checkReceipt(customerService, customer, 62);
    assert.equal(livePlan.testPurchasesOnly, false);
    assert.equal(livePlan.quotaBytes, 50_000_000_000);
    assert.equal(livePlan.usedBytes, 34);
    await assert.rejects(checkReceipt(customerService, customer, 63), isCode('permission-denied'));
    await assert.rejects(checkReceipt(ownerService, owner, 64), isCode('permission-denied'));
    assert.equal(records.has(`gallipickProductionBillingAccounts/${ownerHash}`), false);
    assert.equal(records.has(`gallipickProductionLicenseBillingAccounts/${customerHash}`), false);
    assert.equal((await ownerService.getPlan(owner)).quotaBytes, 10_000_000_000);
    assert.equal((await customerService.getPlan(customer)).quotaBytes, 50_000_000_000);
});

test('mixed-profile Play notifications reconcile each binding in its original billing ledger', async () => {
    const profiles = productionBillingProfiles(PRODUCTION_PROJECT, ownerTestCloudEnv);
    const { serviceFor, purchases } = createHarness();
    const liveService = serviceFor(profiles.primary);
    const ownerService = serviceFor(profiles.ownerTest);
    const owner = googleAccountWithEmail('owner-a', ownerTestEmail);
    const customer = user('public-customer');
    const testToken = token(65);
    const liveToken = token(66);
    const unboundTest = token(67);
    const missingToken = token(68);
    const originalProduct = cloudOffer(10);
    const missing = () => { throw new BackupError('not-found', 'Synthetic missing Play purchase'); };
    purchases.set(testToken, subscription({ uid: owner.uid, product: originalProduct }));
    purchases.set(liveToken, subscription({ uid: customer.uid, product: originalProduct, testPurchase: null }));
    await ownerService.verify(owner, { purchaseToken: testToken });
    await liveService.verify(customer, { purchaseToken: liveToken });

    purchases.set(unboundTest, subscription({ uid: customer.uid, product: originalProduct, linkedPurchaseToken: liveToken }));
    purchases.set(missingToken, missing);
    assert.equal(await liveService.reconcileNotification(renewalEvent(unboundTest)), false);
    assert.equal(await liveService.reconcileNotification(renewalEvent(missingToken)), false);
    assert.equal(await ownerService.reconcileNotification(renewalEvent(missingToken)), false);

    const expires = now + 70_000;
    purchases.set(testToken, subscription({ uid: owner.uid, product: originalProduct, expires }));
    assert.equal(await liveService.reconcileNotification(renewalEvent(testToken)), false);
    assert.equal(await ownerService.reconcileNotification(renewalEvent(testToken)), true);
    assert.equal((await ownerService.getPlan(owner)).expiresAtMs, expires);
    purchases.set(testToken, missing);
    assert.equal(await liveService.reconcileNotification(renewalEvent(testToken)), false);
    assert.equal(await ownerService.reconcileNotification(renewalEvent(testToken)), true);
    assert.equal((await ownerService.getPlan(owner)).quotaBytes, 0);

    purchases.set(liveToken, subscription({ uid: customer.uid, product: originalProduct, testPurchase: null, expires }));
    assert.equal(await liveService.reconcileNotification(renewalEvent(liveToken)), true);
    assert.equal((await liveService.getPlan(customer)).expiresAtMs, expires);
});

test('unbound new Cloud annual purchase is denied, while Play-proven historical annual retains storage and ads', async () => {
    const uid = 'legacy-annual-cloud-holder';
    const { service, purchases, records } = createHarness({ settings: liveCloud });
    const annualPlan = cloudOffer(50, 'annual');
    purchases.set(token(30), subscription({ uid, product: annualPlan, testPurchase: null,
        startTime: '2026-11-21T00:00:00Z' }));
    await assert.rejects(service.verify(user(uid), { purchaseToken: token(30), cloudProtocolVersion: 1 }),
        isCode('failed-precondition'));
    assert.equal((await service.getPlan(user(uid))).quotaBytes, 0);

    purchases.set(token(31), subscription({ uid, product: annualPlan, testPurchase: null,
        startTime: '2026-11-18T12:00:00Z' }));
    const plan = await service.verify(user(uid), { purchaseToken: token(31), cloudProtocolVersion: 1 });
    assert.equal(plan.activeProductId, annualPlan.productId);
    assert.equal(plan.activeBasePlanId, 'annual');
    assert.equal(plan.quotaBytes, annualPlan.quotaBytes);
    assert.equal(plan.products.some(p => p.productId === annualPlan.productId && p.basePlanId === 'annual'), true);
    assert.equal(plan.products.filter(p => p.kind === 'CLOUD' && p.basePlanId === 'annual').length, 1);
    assert.equal(plan.legacyRecoveryProducts.length, 2);
    assert.equal(plan.legacyRecoveryProducts.some(product =>
        product.productId === annualPlan.productId && product.basePlanId === 'annual'), false);
    const owner = accountId(uid);
    assert.equal(Object.values(records.get(`gallipickProductionBillingAccounts/${owner}`).entitlements)
        .some(p => p.basePlanId === 'annual'), true);

    // A known bound historical receipt can be revalidated even if the provider
    // omits startTime; this never grants a new annual purchase token.
    purchases.set(token(31), subscription({ uid, product: annualPlan, testPurchase: null,
        startTime: null }));
    assert.equal((await service.verify(user(uid),
        { purchaseToken: token(31), cloudProtocolVersion: 1 })).activeBasePlanId, 'annual');

    purchases.set(token(32), subscription({ uid: 'new-annual-buyer', product: cloudOffer(10, 'annual'),
        testPurchase: null, startTime: '2026-11-20T00:30:00Z' }));
    await assert.rejects(service.verify(user('new-annual-buyer'),
        { purchaseToken: token(32), cloudProtocolVersion: 1 }), isCode('failed-precondition'));
});

test('annual Cloud cutoff is fail-closed without a Play startTime for an unbound receipt', async () => {
    const { service, purchases } = createHarness({ settings: liveCloud });
    purchases.set(token(33), subscription({ product: cloudOffer(10, 'annual'),
        testPurchase: null, startTime: null }));
    await assert.rejects(service.verify(user('owner-a'),
        { purchaseToken: token(33), cloudProtocolVersion: 1 }), isCode('failed-precondition'));
});

test('GP-LIFECYCLE-PLAY-01: opt-in production escrow saves only KMS ciphertext with verified paid Cloud rights', async () => {
    const encryptedCalls = [];
    const escrow = {
        mode: 'live',
        async encrypt({ purchaseToken, tokenHash, owner }) {
            encryptedCalls.push({ tokenHash, owner });
            assert.equal(tokenHash, accountId(purchaseToken));
            return { formatVersion: 1, owner, mode: 'live', tokenHash,
                keyResource: 'projects/gallipick-production/locations/asia-northeast3/keyRings/gallipick-billing/cryptoKeys/subscription-token',
                ciphertext: Buffer.from('simulated-unreadable-kms-ciphertext-v1').toString('base64') };
        },
    };
    const { purchases, records, service } = createHarness({
        settings: { ...liveCloud, tokenEscrowEnabled: true }, tokenEscrow: escrow,
    });
    const uid = 'new-customer-using-kms';
    const owner = accountId(uid);
    const receipt = token(101);
    purchases.set(receipt, subscription({ uid, product: cloudOffer(50), testPurchase: null }));
    const verified = await verify(service, uid, receipt);
    assert.equal(verified.quotaBytes, 50_000_000_000);
    assert.equal(verified.activeProductId, 'gallipick_cloud_50gb');
    const escrowHash = accountId(receipt);
    const stored = records.get(`gallipickProductionBillingTokenEscrows/${escrowHash}`);
    assert.equal(stored.owner, owner);
    assert.equal(stored.tokenHash, escrowHash);
    assert.equal(stored.mode, 'live');
    assert.equal(stored.formatVersion, 1);
    assert.equal(stored.checkedAtMs, now);
    assert.equal(encryptedCalls.length, 1);
    assert.equal(JSON.stringify([...records]).includes(receipt), false);
    assert.equal((await service.getPlan(user(uid))).quotaBytes, 50_000_000_000);
});

test('GP-LIFECYCLE-PLAY-01: KMS outages cannot revoke paid rights or authorize destruction', async () => {
    const { purchases, records, service } = createHarness({
        settings: { ...liveCloud, tokenEscrowEnabled: true },
        tokenEscrow: {
            async encrypt() { throw new Error('KMS outage with potential sensitive request info'); },
        },
    });
    const uid = 'paid-user-with-kms-outage';
    const receipt = token(102);
    purchases.set(receipt, subscription({ uid, product: cloudOffer(10), testPurchase: null }));
    const verified = await verify(service, uid, receipt);
    assert.equal(verified.quotaBytes, 10_000_000_000);
    assert.equal(records.has(`gallipickProductionBillingTokenEscrows/${accountId(receipt)}`), false);
    assert.equal((await service.getPlan(user(uid))).quotaBytes, 10_000_000_000);
    assert.equal(JSON.stringify([...records]).includes(receipt), false);
});

test('GP-LIFECYCLE-PLAY-01: default-off and development plans never store purchase token ciphertext', async () => {
    const calls = [];
    const tokenEscrow = { async encrypt() { calls.push(1); throw new Error('must not encrypt'); } };
    const liveHarness = createHarness({ settings: liveCloud, tokenEscrow });
    const liveReceipt = token(103);
    liveHarness.purchases.set(liveReceipt, subscription({ product: cloudOffer(10), testPurchase: null }));
    assert.equal((await verify(liveHarness.service, 'owner-a', liveReceipt)).quotaBytes, 10_000_000_000);
    assert.equal(calls.length, 0);
    assert.equal([...liveHarness.records.keys()].some(path => path.includes('TokenEscrows/')), false);

    const devHarness = createHarness({ settings: { enabled: true, products, tokenEscrowEnabled: true }, tokenEscrow });
    const devReceipt = token(104);
    devHarness.purchases.set(devReceipt, subscription());
    assert.equal((await verify(devHarness.service, 'owner-a', devReceipt)).quotaBytes, 100);
    assert.equal(calls.length, 0);
    assert.equal([...devHarness.records.keys()].some(path => path.includes('TokenEscrows/')), false);
});

test('GP-LIFECYCLE-PLAY-01: license-test escrow cannot overlap production live token scope', async () => {
    const encryptedModes = [];
    const vault = {
        async encrypt({ tokenHash, owner }) {
            encryptedModes.push('license-test');
            return { formatVersion: 1, mode: 'license-test', owner, tokenHash,
                keyResource: 'projects/gallipick-production/locations/asia-northeast3/keyRings/gallipick-billing/cryptoKeys/subscription-token',
                ciphertext: Buffer.from('synthetic-license-escrow-data-only').toString('base64') };
        },
    };
    const { purchases, records, service } = createHarness({
        settings: { ...licenseCloud, tokenEscrowEnabled: true }, tokenEscrow: vault,
    });
    const receipt = token(105);
    purchases.set(receipt, subscription({ uid: 'owner-a', product: cloudOffer(50), testPurchase: {} }));
    const verified = await verify(service, 'owner-a', receipt);
    assert.equal(verified.quotaBytes, 50_000_000_000);
    assert.equal(records.has(`gallipickProductionLicenseBillingTokenEscrows/${accountId(receipt)}`), true);
    assert.equal(records.has(`gallipickProductionBillingTokenEscrows/${accountId(receipt)}`), false);
    assert.deepEqual(encryptedModes, ['license-test']);
});

test('GP-LIFECYCLE-PLAY-01: production escrow flag is OFF by default and only affects approved project', () => {
    assert.equal(liveCloud.tokenEscrowEnabled, false);
    assert.equal(productionBillingSettings('gallipick-dev', {
        ...cloudEnv('live'), GALLIPICK_PRODUCTION_PLAY_TOKEN_ESCROW_ENABLED: 'true',
    }).enabled, false);
    assert.equal(productionBillingSettings(PRODUCTION_PROJECT, {
        ...cloudEnv('live'), GALLIPICK_PRODUCTION_PLAY_TOKEN_ESCROW_ENABLED: 'true',
    }).tokenEscrowEnabled, true);
});
