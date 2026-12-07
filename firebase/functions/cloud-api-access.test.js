import assert from 'node:assert/strict';
import test from 'node:test';
import { cloudOperationAccess, firstCheckoutAvailable } from './cloud-api-access.js';

test('every public Cloud operation has an explicit least-privilege access class', () => {
    for (const action of ['list', 'download', 'status']) {
        assert.equal(cloudOperationAccess(action), 'read', action);
    }
    for (const action of ['begin', 'finish', 'getPart']) {
        assert.equal(cloudOperationAccess(action), 'write', action);
    }
    for (const action of ['getPlan', 'verify', null, '__proto__', 'delete', 'cancel', 'lock']) {
        assert.equal(cloudOperationAccess(action), null);
    }
});

test('secret Cloud reads and writes cannot bypass the same lifecycle guard', () => {
    for (const action of ['status', 'unlock', 'listBackups', 'getBackupDownload', 'getBackupStatus']) {
        assert.equal(cloudOperationAccess(action, true), 'read');
    }
    for (const action of ['setup', 'beginBackup', 'finishBackup', 'getBackupPart']) {
        assert.equal(cloudOperationAccess(action, true), 'write');
    }
    assert.equal(cloudOperationAccess('lock', true), 'revoke');
    for (const action of [null, '', 'delete', 'verify', 'getPlan', 'constructor']) {
        assert.equal(cloudOperationAccess(action, true), null);
    }
});

test('first checkout preserves its verified mode and checks the product against Cloud availability', () => {
    const storage = { productId: 'gallipick_cloud_10gb', basePlanId: 'monthly' };
    const standalone = { productId: 'gallipick_ad_free', basePlanId: 'monthly' };
    const plan = { enabled: true, testPurchasesOnly: false, cloudCheckoutAllowed: false, products: [storage, standalone] };
    assert.equal(firstCheckoutAvailable(plan, { ...storage, testPurchasesOnly: false }), false);
    assert.equal(firstCheckoutAvailable(plan, { ...standalone, testPurchasesOnly: false }), true);
    assert.equal(firstCheckoutAvailable({ ...plan, cloudCheckoutAllowed: true },
        { ...storage, testPurchasesOnly: false }), true);
    assert.equal(firstCheckoutAvailable({ ...plan, cloudCheckoutAllowed: true },
        { ...storage, testPurchasesOnly: true }), false);
    assert.equal(firstCheckoutAvailable(plan, standalone), false);
    assert.equal(firstCheckoutAvailable(plan, { ...standalone, basePlanId: 'annual', testPurchasesOnly: false }), false);
});
