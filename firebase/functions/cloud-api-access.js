import { AD_FREE_PRODUCT_ID } from './monetization-entitlements.js';

// Every public Cloud operation must be classified before it reaches its handler.
const backupReads = new Set(['list', 'download', 'status']);
const backupWrites = new Set(['begin', 'finish', 'getPart']);
const secretReads = new Set(['status', 'unlock', 'listBackups', 'getBackupDownload', 'getBackupStatus']);
const secretWrites = new Set(['setup', 'beginBackup', 'finishBackup', 'getBackupPart']);

export function firstCheckoutAvailable(plan, input) {
    return plan.enabled && typeof input?.testPurchasesOnly === 'boolean' &&
        plan.testPurchasesOnly === input.testPurchasesOnly &&
        (plan.cloudCheckoutAllowed || input.productId === AD_FREE_PRODUCT_ID) &&
        plan.products.some(product => product.productId === input.productId && product.basePlanId === input.basePlanId);
}

export function cloudOperationAccess(operation, secret = false) {
    if (secret && operation === 'lock') return 'revoke';
    const reads = secret ? secretReads : backupReads;
    const writes = secret ? secretWrites : backupWrites;
    if (reads.has(operation)) return 'read';
    if (writes.has(operation)) return 'write';
    return null;
}
