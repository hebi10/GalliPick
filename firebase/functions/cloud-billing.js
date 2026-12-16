import { createHash, randomBytes } from 'node:crypto';
import { AggregateField } from 'firebase-admin/firestore';
import { authorize, BackupError, createRequestLimiter, PILOT_MAX_OWNER_FILES, PRODUCTION_BACKUP_PROTOCOL_VERSION,
    PRODUCTION_MAX_FILE_BYTES, PRODUCTION_MAX_OWNER_FILES, readAllocation } from './backup.js';
import { productionMonetizationCatalog, productionNewSaleCatalog,
    verifiedMonetizationBenefits } from './monetization-entitlements.js';
import { cloudAccountAccess } from './cloud-retention-policy.js';
import { ADMIN_MANUAL_GRANTS_COLLECTION, manualGrantDocumentId,
    trustedManualGrant } from './admin-manual-policy.js';
import { tokenEscrowDocumentPath } from './play-token-escrow.js';

export const PILOT_ACCOUNT_QUOTA_BYTES = 1024 ** 3;
export const PLAY_BILLING_PACKAGE = 'com.hebi.gallipick';
export const PRODUCTION_PROJECT = 'gallipick-production';
const MAX_CURRENT_TOKENS = 20;
// Existing Cloud annual contracts remain valid; 2026-11-20 00:00 KST onward is new-sale blocked.
const CLOUD_ANNUAL_LEGACY_CUTOFF_MS = Date.parse('2026-11-20T00:00:00+09:00');
const HASH = /^[a-f0-9]{64}$/;
const PRODUCT_ID = /^[a-z0-9][a-z0-9_.]{0,149}$/;
const BASE_PLAN_ID = /^[a-z0-9][a-z0-9-]{0,62}$/;
const PURCHASE_TOKEN = /^[\x21-\x7e]{8,4096}$/;
const CHECKOUT_INTENT_ID = /^[A-Za-z0-9_-]{32}$/;
const PLAY_ORDER_ID = /^GPA\.\d{4}-\d{4}-\d{4}-\d{5}(?:\.{1,2}\d{1,12})?$/;
const TEST_EMAIL = /^[a-z0-9]+(?:[._+-][a-z0-9]+)*@[a-z0-9]+(?:[.-][a-z0-9]+)*\.[a-z]{2,63}$/;
const ACCEPTED_SUBSCRIPTION_STATES = new Set(['SUBSCRIPTION_STATE_ACTIVE', 'SUBSCRIPTION_STATE_IN_GRACE_PERIOD',
    'SUBSCRIPTION_STATE_CANCELED']);
const INACTIVE_SUBSCRIPTION_STATES = new Set(['SUBSCRIPTION_STATE_PAUSED', 'SUBSCRIPTION_STATE_ON_HOLD',
    'SUBSCRIPTION_STATE_EXPIRED']);
const UNCOMPLETED_SUBSCRIPTION_STATES = new Set(['SUBSCRIPTION_STATE_PENDING', 'SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED']);
const SUBSCRIPTION_REVOKED = 12;
const SUBSCRIPTION_PURCHASED = 4;
const CHECKOUT_INTENT_TTL_MS = 30 * 60 * 1000;
const CHECKOUT_INTENT_LIMIT = 4;
const CHECKOUT_RECOVERY_MS = 72 * 60 * 60 * 1000;
const VOIDED_SUBSCRIPTION = 1;
const FULL_REFUND = 1;
const VOIDED_LOOKBACK_MS = 3 * 24 * 60 * 60 * 1000;
const VOIDED_PAGE_SIZE = 50;
const VOIDED_MAX_PAGES = 4;
const VOIDED_CATCH_UP_BUDGET_MS = 60_000;
const ACK_PENDING = 'ACKNOWLEDGEMENT_STATE_PENDING';
const ACK_COMPLETE = 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED';
const hash = value => createHash('sha256').update(value).digest('hex');
const validTestEmail = email => email.length <= 254 && email.indexOf('@') <= 64 && TEST_EMAIL.test(email);

function verifiedGoogleEmail(auth) {
    const token = auth?.token;
    return token?.firebase?.sign_in_provider === 'google.com' && token.email_verified === true &&
        typeof token.email === 'string' ? token.email.toLowerCase() : null;
}

function billingReconciliationBlocked(exit) {
    return exit && (exit.scope === 'ACCOUNT' || !['COMPLETED', 'RESUMED'].includes(exit.status));
}

// Keep expired selections only for delayed Play notifications. A 30-minute slot
// can leave at most one unconsumed record per interval in this bounded window.
function retainedCheckoutIntents({ checkoutIntents, checkoutIntent }, time) {
    const stored = Array.isArray(checkoutIntents) ? checkoutIntents : [checkoutIntent];
    return stored.filter(intent => typeof intent?.id === 'string' && CHECKOUT_INTENT_ID.test(intent.id) &&
        Number.isSafeInteger(intent.createdAtMs) && intent.createdAtMs >= 0 && intent.createdAtMs <= time &&
        Number.isSafeInteger(intent.expiresAtMs) && intent.expiresAtMs === intent.createdAtMs + CHECKOUT_INTENT_TTL_MS &&
        time - intent.expiresAtMs < CHECKOUT_RECOVERY_MS);
}

export function billingSettings(project, env) {
    if (project !== 'gallipick-dev' || env.GALLIPICK_BILLING_ENABLED !== 'true') return { enabled: false, products: [] };
    try {
        const raw = JSON.parse(env.GALLIPICK_BILLING_TEST_PRODUCTS);
        if (!Array.isArray(raw) || raw.length < 1 || raw.length > 2) throw new Error('invalid catalog');
        const products = raw.map(({ productId, basePlanId, quotaBytes }) => {
            if (typeof productId !== 'string' || !PRODUCT_ID.test(productId) || typeof basePlanId !== 'string'
                || !BASE_PLAN_ID.test(basePlanId) || !Number.isSafeInteger(quotaBytes) || quotaBytes <= 0
                || quotaBytes > PILOT_ACCOUNT_QUOTA_BYTES) throw new Error('invalid plan');
            return { productId, basePlanId, quotaBytes };
        });
        if (new Set(products.map(plan => plan.productId)).size !== products.length) throw new Error('duplicate product');
        return { enabled: true, products };
    } catch {
        throw new BackupError('failed-precondition', 'The billing pilot product configuration is invalid.');
    }
}

export function productionBillingSettings(project, env) {
    if (project !== PRODUCTION_PROJECT || env.GALLIPICK_PRODUCTION_AD_FREE_ENABLED !== 'true') {
        return { enabled: false, products: [], mode: 'disabled', users: new Set(), emails: new Set(),
            cloudEnabled: false, retentionEnabled: false, manualGrantsEnabled: false, tokenEscrowEnabled: false,
            maxOriginalBytes: null, backupNamespace: null };
    }
    const mode = env.GALLIPICK_PRODUCTION_BILLING_MODE;
    const users = new Set((env.GALLIPICK_PRODUCTION_BILLING_TEST_UIDS ?? '').split(',')
        .map(uid => uid.trim()).filter(Boolean));
    const emails = new Set((env.GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS ?? '').split(',')
        .map(email => email.trim()).filter(Boolean));
    const licenseAudienceSize = users.size + emails.size;
    if (!['license-test', 'live'].includes(mode) || (mode === 'license-test' && licenseAudienceSize === 0)
        || (mode === 'live' && licenseAudienceSize !== 0) || licenseAudienceSize > 10
        || [...users].some(uid => !/^[A-Za-z0-9_-]{1,128}$/.test(uid))
        || [...emails].some(email => !validTestEmail(email))) {
        throw new BackupError('failed-precondition', 'The production billing configuration is invalid.');
    }
    const configuredLimit = env.GALLIPICK_PRODUCTION_CLOUD_MAX_ORIGINAL_BYTES;
    const fileLimit = /^[1-9][0-9]{0,8}$/.test(configuredLimit ?? '') ? Number(configuredLimit) : 0;
    const cloudEnabled = env.GALLIPICK_PRODUCTION_CLOUD_ENABLED === 'true'
        && (mode === 'license-test' || env.GALLIPICK_PRODUCTION_CLOUD_LIVE_ENABLED === 'true')
        && fileLimit > 0 && fileLimit <= PRODUCTION_MAX_FILE_BYTES;
    const manualGrantsEnabled = env.GALLIPICK_PRODUCTION_MANUAL_GRANTS_ENABLED === 'true';
    if (manualGrantsEnabled && cloudEnabled &&
        env.GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED !== 'true') {
        throw new BackupError('failed-precondition',
            'Manual Cloud benefits require the verified seven-day retention policy.');
    }
    const backupNamespace = mode === 'live' ? 'gallipickProductionBackup' : 'gallipickProductionLicenseBackup';
    const verificationProducts = productionMonetizationCatalog(true);
    const cloudOnlySales = env.GALLIPICK_PRODUCTION_CLOUD_ONLY_SALES === 'true';
    const catalog = productionNewSaleCatalog(cloudEnabled);
    const products = cloudOnlySales ? catalog.filter(plan => plan.kind === 'CLOUD') : catalog;
    return { enabled: true, products, verificationProducts, mode, users, emails, cloudEnabled, cloudOnlySales,
        retentionEnabled: cloudEnabled && env.GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED === 'true',
        manualGrantsEnabled,
        tokenEscrowEnabled: env.GALLIPICK_PRODUCTION_PLAY_TOKEN_ESCROW_ENABLED === 'true',
        maxOriginalBytes: cloudEnabled ? fileLimit : null, backupNamespace,
        replacementCheckoutEnabled: cloudEnabled && env.GALLIPICK_PRODUCTION_CLOUD_UPLOADS_PAUSED === 'false' };
}

export function productionBillingProfiles(project, env) {
    const primary = productionBillingSettings(project, env);
    const ownerEmail = env.GALLIPICK_PRODUCTION_BILLING_OWNER_TEST_EMAIL?.trim();
    if (!ownerEmail) return { primary, ownerTest: null };
    if (primary.mode !== 'live' || !validTestEmail(ownerEmail)) {
        throw new BackupError('failed-precondition', 'The separate owner test billing configuration is invalid.');
    }
    const ownerTest = productionBillingSettings(project, {
        ...env,
        GALLIPICK_PRODUCTION_BILLING_MODE: 'license-test',
        GALLIPICK_PRODUCTION_BILLING_TEST_UIDS: '',
        GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS: ownerEmail,
    });
    return { primary, ownerTest };
}

export function productionBillingProfileForAccount({ primary, ownerTest }, auth) {
    return typeof auth?.uid === 'string' && auth.uid.length > 0 && ownerTest?.emails.has(verifiedGoogleEmail(auth))
        ? ownerTest : primary;
}

export async function reconcileRecentVoidedSubscriptions({ play, billingServices, nowMs = Date.now(),
    maximumPages = VOIDED_MAX_PAGES }) {
    if (!Number.isSafeInteger(nowMs) || nowMs <= VOIDED_LOOKBACK_MS || !Number.isSafeInteger(maximumPages) ||
        maximumPages < 1 || maximumPages > VOIDED_MAX_PAGES || !Array.isArray(billingServices) ||
        billingServices.length < 1 || billingServices.length > 2) {
        throw new BackupError('invalid-argument', 'A bounded production billing catch-up is required.');
    }
    const result = { scanned: 0, reconciled: 0, failed: 0, saturated: false, retryNeeded: false };
    const deadline = Date.now() + VOIDED_CATCH_UP_BUDGET_MS;
    const seenCursors = new Set();
    let pageToken;
    for (let pageIndex = 0; pageIndex < maximumPages; pageIndex++) {
        let page;
        try {
            page = await play.listVoidedSubscriptions({ startTimeMs: nowMs - VOIDED_LOOKBACK_MS,
                endTimeMs: nowMs, maxResults: VOIDED_PAGE_SIZE, pageToken });
        } catch {
            // Play errors may include customer metadata or continuation tokens.
            result.failed++;
            break;
        }
        if (!Array.isArray(page?.purchases) || page.purchases.length > VOIDED_PAGE_SIZE) {
            result.failed++;
            break;
        }
        for (const purchase of page.purchases) {
            if (Date.now() >= deadline) {
                result.saturated = true;
                break;
            }
            result.scanned++;
            const { purchaseToken, orderId, voidedTimeMillis, voidedQuantity } = purchase ?? {};
            const voidedAt = Number(voidedTimeMillis);
            if (typeof purchaseToken !== 'string' || !PURCHASE_TOKEN.test(purchaseToken) ||
                typeof orderId !== 'string' || !PLAY_ORDER_ID.test(orderId) || voidedQuantity != null ||
                typeof voidedTimeMillis !== 'string' || !/^\d{1,16}$/.test(voidedTimeMillis) ||
                !Number.isSafeInteger(voidedAt) || voidedAt <= 0 || voidedAt > nowMs) continue;
            // The listing includes one-time purchases too. A bound subscription and a matching canonical
            // order are both required in the same guarded path used for Play notifications.
            const message = { packageName: PLAY_BILLING_PACKAGE, voidedPurchaseNotification: {
                purchaseToken, orderId, productType: VOIDED_SUBSCRIPTION, refundType: FULL_REFUND,
            } };
            try {
                for (const billing of billingServices) {
                    if (await billing.reconcileNotification(message, { readOnlyPlay: true })) {
                        result.reconciled++;
                        break;
                    }
                }
            } catch {
                result.failed++;
            }
        }
        if (result.saturated || !page.nextPageToken) break;
        if (Date.now() >= deadline || pageIndex + 1 === maximumPages || seenCursors.has(page.nextPageToken)) {
            result.saturated = true;
            break;
        }
        pageToken = page.nextPageToken;
        seenCursors.add(pageToken);
    }
    result.retryNeeded = result.failed > 0 || result.saturated;
    return result;
}

function purchaseLine(purchase, settings, now) {
    const items = purchase.lineItems;
    const products = settings.verificationProducts ?? settings.products;
    const invalid = () => new BackupError('failed-precondition', 'The purchase does not match an enabled subscription plan.');
    if (!Array.isArray(items) || (items.length !== 1 &&
        (!settings.verificationProducts || items.length !== 2 || !purchase.linkedPurchaseToken))) throw invalid();
    const lines = items.map(item => {
        const plan = products.find(candidate => candidate.productId === item?.productId
            && candidate.basePlanId === item.offerDetails?.basePlanId);
        const knownProduct = products.some(candidate => candidate.productId === item?.productId);
        const expiresAtMs = Date.parse(item?.expiryTime);
        if (!knownProduct || item.prepaidPlan || item.deferredItemRemoval != null) throw invalid();
        return { item, plan, expiresAtMs };
    });
    const verifiedLine = line => {
        if (!line?.plan || !line.item.autoRenewingPlan) throw invalid();
        return line;
    };
    if (lines.length === 1) return verifiedLine(lines[0]);

    // Play lists the old entitlement and its scheduled replacement on the same token.
    const scheduled = lines.find(({ item }) => item.expiryTime == null);
    if (scheduled) {
        const current = verifiedLine(lines.find(line => line !== scheduled));
        if (!Number.isFinite(current.expiresAtMs)
            || current.item.deferredItemReplacement?.productId !== scheduled.item.productId
            || scheduled.item.deferredItemReplacement != null
            || (current.plan === scheduled.plan)) throw invalid();
        const scheduledReplacement = scheduled.plan ? { productId: scheduled.plan.productId,
            basePlanId: scheduled.plan.basePlanId, effectiveAtMs: current.expiresAtMs } : null;
        return { ...current, scheduledReplacement, purchasedProductId: scheduled.item.productId };
    }
    if (lines.some(({ item, expiresAtMs }) => item.deferredItemReplacement != null || !Number.isFinite(expiresAtMs))) {
        throw invalid();
    }
    const effective = lines.filter(line => line.expiresAtMs > now);
    if (effective.length > 1) throw invalid();
    // The retained historical item is never eligible once a replacement is effective.
    return verifiedLine(effective[0] ?? lines.find(line => line.plan && line.item.autoRenewingPlan));
}

function playRecurringPrice(price) {
    const units = price?.units ?? '0';
    const nanos = price?.nanos ?? 0;
    if (typeof price?.currencyCode !== 'string' || !/^[A-Z]{3}$/.test(price.currencyCode)
        || typeof units !== 'string' || !/^(0|[1-9][0-9]{0,9})$/.test(units)
        || !Number.isSafeInteger(nanos) || nanos < 0 || nanos >= 1_000_000_000 || nanos % 1_000 !== 0) return null;
    const amountMicros = Number(units) * 1_000_000 + nanos / 1_000;
    if (!Number.isSafeInteger(amountMicros) || amountMicros <= 0) return null;
    return { amountMicros, currencyCode: price.currencyCode };
}

// Play exposes the previous token before acknowledging a Store resubscription.
// It identifies a local record only. It is not a replacement token or a token to query.
function expiredPurchaseHash(purchase) {
    const token = purchase.outOfAppPurchaseContext?.expiredPurchaseToken;
    return typeof token === 'string' && PURCHASE_TOKEN.test(token) ? hash(token) : null;
}

function inspectPurchase(purchase, owner, settings, now) {
    const production = settings.mode !== undefined;
    const isTestPurchase = Boolean(purchase?.testPurchase) && typeof purchase.testPurchase === 'object'
        && !Array.isArray(purchase.testPurchase);
    const validMode = settings.mode === 'live' ? purchase?.testPurchase == null : isTestPurchase;
    const externalOwner = purchase?.externalAccountIdentifiers?.obfuscatedExternalAccountId;
    if (!purchase || typeof purchase !== 'object' || !validMode
        || (production ? externalOwner != null && externalOwner !== owner : externalOwner !== owner)) {
        throw new BackupError('permission-denied', 'The Play purchase is not linked to this account or billing environment.');
    }
    const linked = purchase.linkedPurchaseToken;
    if (linked != null && (typeof linked !== 'string' || !PURCHASE_TOKEN.test(linked))) {
        throw new BackupError('failed-precondition', 'The Play subscription replacement could not be verified.');
    }
    const { item, plan, expiresAtMs, scheduledReplacement, purchasedProductId = plan.productId } =
        purchaseLine(purchase, settings, now);
    const active = ACCEPTED_SUBSCRIPTION_STATES.has(purchase.subscriptionState);
    const uncompleted = UNCOMPLETED_SUBSCRIPTION_STATES.has(purchase.subscriptionState);
    const eligible = active && expiresAtMs > now;
    const acknowledgement = purchase.acknowledgementState;
    if ((!active && !uncompleted && !INACTIVE_SUBSCRIPTION_STATES.has(purchase.subscriptionState))
        || (active && !Number.isFinite(expiresAtMs)) || (eligible && acknowledgement !== ACK_PENDING && acknowledgement !== ACK_COMPLETE)) {
        throw new BackupError('failed-precondition', 'The Play subscription status could not be verified.');
    }
    const canReplace = settings.replacementCheckoutEnabled && eligible && externalOwner === owner
        && purchase.subscriptionState === 'SUBSCRIPTION_STATE_ACTIVE' && acknowledgement === ACK_COMPLETE
        && item.autoRenewingPlan.autoRenewEnabled === true && item.deferredItemReplacement == null;
    const entitlement = eligible ? { ...plan, expiresAtMs, checkedAtMs: now } : null;
    if (entitlement && scheduledReplacement) entitlement.scheduledReplacement = scheduledReplacement;
    return {
        purchasedProductId,
        externalOwner,
        entitlement,
        checkoutIntentId: purchase.externalAccountIdentifiers?.obfuscatedExternalProfileId,
        inAppCheckout: purchase.outOfAppPurchaseContext == null,
        expiredHash: expiredPurchaseHash(purchase),
        expiredOwner: purchase.outOfAppPurchaseContext?.expiredExternalAccountIdentifiers?.obfuscatedExternalAccountId,
        latestSuccessfulOrderId: item.latestSuccessfulOrderId,
        acknowledge: eligible && acknowledgement === ACK_PENDING,
        linkedHash: !uncompleted && typeof linked === 'string' ? hash(linked) : null,
        replacementSourcePrice: canReplace ? playRecurringPrice(item.autoRenewingPlan.recurringPrice) : null,
        hasAnnualCloud: production && purchase.lineItems.some(line =>
            line?.offerDetails?.basePlanId === 'annual' &&
            settings.verificationProducts?.some(product => product.kind === 'CLOUD' &&
                product.productId === line.productId && product.basePlanId === 'annual')),
        purchaseStartedAtMs: typeof purchase.startTime === 'string' ? Date.parse(purchase.startTime) : NaN,
        cloudEvidence: production && plan.kind === 'CLOUD' && Number.isSafeInteger(expiresAtMs)
            && expiresAtMs >= 0 && !uncompleted ? {
                expiresAtMs, productId: plan.productId, basePlanId: plan.basePlanId,
                recoveryAllowed: active || purchase.subscriptionState === 'SUBSCRIPTION_STATE_EXPIRED',
            } : null,
    };
}

function currentPlan(record, products, now) {
    return Object.values(record?.entitlements ?? {}).flatMap(entitlement => {
        const plan = products.find(candidate => candidate.productId === entitlement?.productId
            && candidate.basePlanId === entitlement?.basePlanId);
        if (!plan || !Number.isSafeInteger(entitlement.expiresAtMs) || entitlement.expiresAtMs <= now
            || !Number.isSafeInteger(entitlement.checkedAtMs) || entitlement.checkedAtMs > now
            || !Number.isSafeInteger(entitlement.quotaBytes)
            || entitlement.quotaBytes <= 0) return [];
        return [{ ...entitlement, quotaBytes: Math.min(plan.quotaBytes, entitlement.quotaBytes, PILOT_ACCOUNT_QUOTA_BYTES) }];
    }).sort((left, right) => right.quotaBytes - left.quotaBytes || right.expiresAtMs - left.expiresAtMs)[0] ?? null;
}

export function createBillingService({ db, play, settings, pilotUsers, tokenEscrow = null, now = Date.now }) {
    const production = settings.mode !== undefined;
    const scope = settings.mode === 'live' ? 'gallipickProductionBilling' : production
        ? 'gallipickProductionLicenseBilling' : 'gallipickCloudBilling';
    const ownerRef = owner => db.doc(`${scope}Accounts/${owner}`);
    const tokenRef = tokenHash => db.doc(`${scope}Tokens/${tokenHash}`);
    const escrowRef = tokenHash => db.doc(tokenEscrowDocumentPath(settings.mode, tokenHash));
    const backupOwnerPath = owner => `${production ? settings.backupNamespace : 'gallipickBackup'}Accounts/${owner}`;
    const usageRef = owner => db.doc(backupOwnerPath(owner));
    const manualGrantRef = owner => db.doc(`${ADMIN_MANUAL_GRANTS_COLLECTION}/${manualGrantDocumentId(owner, settings.mode)}`);
    const manualBenefit = (record, owner, time = now()) =>
        production && settings.manualGrantsEnabled
            ? trustedManualGrant(record, time, owner, settings.mode) : null;
    const users = production ? settings.users : pilotUsers;
    const emails = settings.emails ?? new Set();
    const allowedOwners = new Set([...(users ?? [])].map(hash));
    const allowedEmailHashes = new Set([...emails].map(hash));
    const countProductionRequest = createRequestLimiter(db, `${scope}RequestLimits`, 120);
    function authorizeAccount(auth) {
        const email = verifiedGoogleEmail(auth);
        const licenseEmailHash = settings.mode === 'license-test' && emails.has(email) ? hash(email) : null;
        const owner = authorize(auth, users, settings.mode === 'live' || settings.mode === 'disabled' || licenseEmailHash !== null);
        return { owner, licenseEmailHash };
    }
    const pausedProductionPlan = { enabled: false, products: [], activeProductId: null,
        activeBasePlanId: null, expiresAtMs: null, adFreeProductId: null, adFreeBasePlanId: null,
        adFreeExpiresAtMs: null, backupAvailable: false, testPurchasesOnly: settings.mode === 'license-test',
        uploadAllowed: false, obfuscatedAccountId: null, quotaBytes: 0, usedBytes: 0,
        scheduledReplacement: null, replacementSourceAllowed: false, replacementSourcePrice: null };
    const trustedProducts = settings.verificationProducts ?? settings.products;
    const productionBenefits = (account, time = now()) =>
        verifiedMonetizationBenefits(Object.values(account?.entitlements ?? {}), trustedProducts, time);

    function lifecycleForAccount(account, evaluatedAt = now()) {
        const paid = productionBenefits(account, evaluatedAt);
        const history = account?.cloudLifecycle;
        const lastExpiry = Number.isSafeInteger(history?.expiresAtMs) && history.expiresAtMs >= 0
            ? history.expiresAtMs : null;
        const requestedAt = Number.isSafeInteger(history?.deletionRequestedAtMs)
            && history.deletionRequestedAtMs >= 0 ? history.deletionRequestedAtMs : null;
        try {
            return cloudAccountAccess({
                nowMs: evaluatedAt,
                activeCloudExpiryMs: paid.cloudExpiresAtMs ?? null,
                lastVerifiedCloudExpiryMs: lastExpiry,
                recoveryAllowed: history?.recoveryAllowed === true,
                deletionRequestedAtMs: requestedAt,
            });
        } catch {
            throw new BackupError('failed-precondition', 'The Cloud retention record needs reconciliation.');
        }
    }

    async function countVerifiedMedia(owner) {
        const maximum = production ? PRODUCTION_MAX_OWNER_FILES : PILOT_MAX_OWNER_FILES;
        try {
            const result = await db.collection(`${backupOwnerPath(owner)}/originals`)
                .where('state', '==', 'VERIFIED').limit(maximum).count().get();
            const count = result.data().count;
            // A result at the limit could be truncated. Leave it out rather than presenting a partial count.
            return Number.isSafeInteger(count) && count >= 0 && count < maximum ? count : null;
        } catch {
            return null;
        }
    }

    async function usageBreakdown(owner, usedBytes) {
        try {
            return await db.runTransaction(async transaction => {
                const { allocatedBytes, files } = readAllocation((await transaction.get(usageRef(owner))).data());
                if (allocatedBytes !== usedBytes || files > PRODUCTION_MAX_OWNER_FILES || files > allocatedBytes) return {};

                // All four catalogs charge the same owner allocation. Read them in the same snapshot as that allocation.
                const catalogs = ['', 'Vault', 'Resumable', 'VaultResumable'];
                const totals = await Promise.all(catalogs.map(async catalog => {
                    const path = `${settings.backupNamespace}${catalog}Accounts/${owner}/originals`;
                    const query = db.collection(path).where('state', '==', 'VERIFIED').limit(files + 1)
                        .aggregate({ count: AggregateField.count(), bytes: AggregateField.sum('sizeBytes') });
                    return (await transaction.get(query)).data();
                }));
                let verifiedFiles = 0;
                let verifiedBytes = 0;
                for (const { count, bytes } of totals) {
                    if (!Number.isSafeInteger(count) || count < 0 || count > files
                        || !Number.isSafeInteger(bytes) || bytes < count || bytes > allocatedBytes
                        || (count === 0 && bytes !== 0)) return {};
                    verifiedFiles += count;
                    verifiedBytes += bytes;
                }
                const reservedBytes = allocatedBytes - verifiedBytes;
                const reservedFiles = files - verifiedFiles;
                if (!Number.isSafeInteger(verifiedBytes) || reservedFiles < 0 || reservedBytes < reservedFiles
                    || (reservedFiles === 0 && reservedBytes !== 0)) return {};
                return { verifiedBytes, reservedBytes };
            }, { readOnly: true });
        } catch {
            // A failed aggregation must not hide the existing allocation or change upload permissions.
            return {};
        }
    }

    async function getPlanForOwner(owner, checkedSource) {
        if (production) {
            if (!settings.enabled) return pausedProductionPlan;
            const [account, usage, exit, manual] = await Promise.all([ownerRef(owner).get(),
                settings.cloudEnabled ? usageRef(owner).get() : null,
                db.doc(`gallipickAccountExitRequests/${owner}`).get(),
                settings.manualGrantsEnabled ? manualGrantRef(owner).get() : null]);
            const current = account.data();
            const exitState = exit.data();
            const mayUpload = !exitState || (exitState.scope === 'CLOUD' && exitState.status === 'RESUMED');
            const evaluatedAt = now();
            const verified = productionBenefits(current, evaluatedAt);
            const manualAccess = manualBenefit(manual?.data(), owner, evaluatedAt);
            const manualCloudBytes = settings.cloudEnabled ? manualAccess?.quotaBytes ?? 0 : 0;
            const manualCanUpload = manualAccess?.mayUploadCloud === true && settings.cloudEnabled;
            const manualCanRead = manualAccess?.mayReadCloud === true && settings.cloudEnabled;
            const lifecycle = settings.retentionEnabled ? lifecycleForAccount(current, evaluatedAt) : null;
            const active = Object.entries(current?.entitlements ?? {}).filter(([key, entitlement]) =>
                HASH.test(key) && Number.isSafeInteger(entitlement?.expiresAtMs) && entitlement.expiresAtMs > evaluatedAt);
            const [activeTokenHash, activeEntitlement] = active.length === 1 && verified.adsRemoved ? active[0] : [];
            const scheduled = activeEntitlement?.scheduledReplacement;
            const scheduledReplacement = scheduled && scheduled.effectiveAtMs === activeEntitlement.expiresAtMs
                && trustedProducts.some(product => product.productId === scheduled.productId
                    && product.basePlanId === scheduled.basePlanId)
                ? { productId: scheduled.productId, basePlanId: scheduled.basePlanId, effectiveAtMs: scheduled.effectiveAtMs }
                : null;
            const replacementSourcePrice = settings.replacementCheckoutEnabled && checkedSource?.price
                && activeTokenHash === checkedSource.tokenHash && current.revision === checkedSource.revision
                && !scheduled ? checkedSource.price : null;
            const usageRecord = usage?.data();
            const usedBytes = usageRecord === undefined ? 0 : usageRecord?.allocatedBytes;
            if (!Number.isSafeInteger(usedBytes) || usedBytes < 0) {
                throw new BackupError('failed-precondition', 'The backup allocation needs reconciliation.');
            }
            const quotaBytes = settings.cloudEnabled ? Math.max(verified.quotaBytes, manualCloudBytes) : 0;
            // An already-paid Cloud subscriber keeps ad removal and is blocked from buying it twice.
            const ownedCloud = verified.cloudProductId
                ? trustedProducts.find(product => product.productId === verified.cloudProductId
                    && product.basePlanId === verified.cloudBasePlanId)
                : null;
            // The current annual Cloud contract may not be sold to new users, but a
            // Play-verified legacy subscriber must still be able to inspect it in Android.
            const legacyOwned = ownedCloud && !settings.products.some(product =>
                product.productId === ownedCloud.productId && product.basePlanId === ownedCloud.basePlanId);
            // Published Android builds use products to recover existing standalone purchases.
            // Play controls standalone offer availability when new sales are closed.
            const standaloneRecovery = settings.cloudOnlySales
                ? trustedProducts.filter(product => product.kind === 'AD_FREE') : [];
            const products = [...settings.products, ...standaloneRecovery];
            if (legacyOwned) products.push(ownedCloud);
            const legacyRecoveryProducts = (settings.verificationProducts ?? [])
                .filter(product => product.kind === 'CLOUD' && product.basePlanId === 'annual' &&
                    !products.some(active => active.productId === product.productId &&
                        active.basePlanId === product.basePlanId));
            // Recovery products are NOT eligible for new-sale offers.
            return { ...pausedProductionPlan, enabled: true, products,
                legacyRecoveryProducts, obfuscatedAccountId: owner,
                activeProductId: verified.cloudProductId, activeBasePlanId: verified.cloudBasePlanId,
                expiresAtMs: verified.cloudExpiresAtMs, adFreeProductId: verified.adFreeProductId,
                adFreeBasePlanId: verified.adFreeBasePlanId, adFreeExpiresAtMs: verified.adFreeExpiresAtMs,
                backupAvailable: settings.cloudEnabled, quotaBytes, usedBytes,
                uploadAllowed: mayUpload && usedBytes < quotaBytes &&
                    (!lifecycle || lifecycle.mayUpload || manualCanUpload),
                ...(manualAccess?.active ? {
                    manualGrantKind: manualAccess.kind,
                    manualGrantExpiresAtMs: manualAccess.expiresAtMs,
                    manualGrantQuotaBytes: manualCloudBytes,
                    manualAdFreeExpiresAtMs: manualAccess.expiresAtMs,
                } : {}),
                ...(exitState?.scope === 'CLOUD' && exitState.status === 'COMPLETED'
                    ? { cloudUploadReactivationRequired: true } : {}),
                scheduledReplacement, replacementSourceAllowed: replacementSourcePrice !== null, replacementSourcePrice,
                ...(lifecycle ? { cloudLifecycleState: lifecycle.state,
                    cloudRecoveryEndsAtMs: lifecycle.recoveryEndsAtMs,
                    cloudDeletionDueAtMs: lifecycle.deletionDueAtMs,
                    cloudReadAllowed: lifecycle.mayBrowse || manualCanRead } : {}) };
        }
        const [account, usage] = await Promise.all([ownerRef(owner).get(), usageRef(owner).get()]);
        const plan = settings.enabled ? currentPlan(account.data(), settings.products, now()) : null;
        const quotaBytes = settings.enabled ? (plan?.quotaBytes ?? 0) : PILOT_ACCOUNT_QUOTA_BYTES;
        const usedBytes = usage.data()?.allocatedBytes ?? 0;
        if (!Number.isSafeInteger(usedBytes) || usedBytes < 0) {
            throw new BackupError('failed-precondition', 'The backup allocation needs reconciliation.');
        }
        return { enabled: settings.enabled, products: settings.products, activeProductId: plan?.productId ?? null,
            expiresAtMs: plan?.expiresAtMs ?? null, uploadAllowed: usedBytes < quotaBytes,
            obfuscatedAccountId: settings.enabled ? owner : null, quotaBytes, usedBytes };
    }

    async function requireBillingAccount(transaction, owner) {
        if (!production) return;
        const exit = (await transaction.get(db.doc(`gallipickAccountExitRequests/${owner}`))).data();
        if (billingReconciliationBlocked(exit)) {
            throw new BackupError('failed-precondition', 'Subscription checks are unavailable during account deletion.');
        }
    }

    function nextRevision(owner) {
        return db.runTransaction(async transaction => {
            await requireBillingAccount(transaction, owner);
            const ref = ownerRef(owner);
            const current = (await transaction.get(ref)).data() ?? { revision: 0, entitlements: {} };
            if (!Number.isSafeInteger(current.revision) || current.revision < 0 || current.revision >= Number.MAX_SAFE_INTEGER) {
                throw new BackupError('failed-precondition', 'The billing record needs reconciliation.');
            }
            const revision = current.revision + 1;
            transaction.set(ref, { ...current, revision });
            return revision;
        });
    }

    function checkoutIntentMatches(intent, owner, purchase, licenseEmailHash, time) {
        return Boolean(intent && purchase?.entitlement && purchase.inAppCheckout && purchase.externalOwner === owner &&
            !purchase.linkedHash && purchase.entitlement.expiresAtMs > time &&
            intent.id === purchase.checkoutIntentId && intent.mode === settings.mode &&
            intent.licenseEmailHash === licenseEmailHash &&
            purchase.purchaseStartedAtMs >= intent.createdAtMs && purchase.purchaseStartedAtMs < intent.expiresAtMs &&
            purchase.purchaseStartedAtMs <= time && time - purchase.purchaseStartedAtMs < CHECKOUT_RECOVERY_MS &&
            intent.productId === purchase.entitlement.productId && intent.basePlanId === purchase.entitlement.basePlanId &&
            settings.products.some(plan => plan.productId === intent.productId && plan.basePlanId === intent.basePlanId));
    }

    function matchesStoreResubscription(account, expired, owner, purchase, licenseEmailHash, time) {
        if (expired?.owner !== owner || expired.retiredBy || expired.invalidated ||
            (expired.licenseEmailHash ?? null) !== licenseEmailHash ||
            (purchase.expiredOwner != null && purchase.expiredOwner !== owner)) return false;

        const plan = purchase.entitlement;
        if (purchase.inAppCheckout || purchase.linkedHash || !purchase.acknowledge ||
            plan?.kind !== 'CLOUD' || plan.basePlanId !== 'monthly' || plan.expiresAtMs <= time ||
            !settings.products.some(item => item.productId === plan.productId && item.basePlanId === plan.basePlanId)) {
            return false;
        }

        // Expiry notifications normally prune the original entitlement. If Play's
        // new purchase arrives first, any remaining record must agree with history.
        const history = account?.cloudLifecycle;
        if (!purchase.expiredHash || history?.tokenHash !== purchase.expiredHash) return false;
        const previous = account.entitlements?.[purchase.expiredHash];
        if (previous && (previous.expiresAtMs !== history.expiresAtMs || previous.productId !== history.productId ||
            previous.basePlanId !== history.basePlanId)) return false;
        return history.productId === plan.productId &&
            history.basePlanId === plan.basePlanId && history.recoveryAllowed === true &&
            history.deletionRequestedAtMs == null && Number.isSafeInteger(history.checkedAtMs) &&
            history.checkedAtMs >= 0 && history.checkedAtMs <= time &&
            Number.isSafeInteger(history.expiresAtMs) && history.expiresAtMs > 0 &&
            history.expiresAtMs <= purchase.purchaseStartedAtMs && purchase.purchaseStartedAtMs <= time;
    }

    function persist(owner, tokenHash, revision, purchase, licenseEmailHash, protectedEscrow = null, notification = null) {
        return db.runTransaction(async transaction => {
            await requireBillingAccount(transaction, owner);
            const account = ownerRef(owner);
            const token = tokenRef(tokenHash);
            const current = (await transaction.get(account)).data();
            const binding = (await transaction.get(token)).data();
            if (current?.revision !== revision) throw new BackupError('aborted', 'A newer billing check completed. Try again.');
            if (binding && binding.owner !== owner) throw new BackupError('permission-denied', 'The purchase belongs to another account.');
            if (binding?.retiredBy || binding?.invalidated) return false;
            if (production && purchase?.hasAnnualCloud && !binding &&
                (!Number.isSafeInteger(purchase.purchaseStartedAtMs) ||
                    purchase.purchaseStartedAtMs >= CLOUD_ANNUAL_LEGACY_CUTOFF_MS)) {
                // Older, already bound annual receipts remain valid; Play startTime is
                // the only accepted proof for an unbound historical purchase.
                throw new BackupError('failed-precondition', 'New annual Cloud purchases are no longer offered.');
            }
            if (!purchase && !binding) throw new BackupError('not-found', 'The Play subscription is no longer available.');
            const prior = purchase?.linkedHash ? tokenRef(purchase.linkedHash) : null;
            const oldBinding = prior ? (await transaction.get(prior)).data() : null;
            const escrowDoc = protectedEscrow && production ? escrowRef(tokenHash) : null;
            const previousEscrow = escrowDoc ? (await transaction.get(escrowDoc)).data() : null;
            if (previousEscrow && (previousEscrow.owner !== owner ||
                previousEscrow.tokenHash !== tokenHash || previousEscrow.mode !== settings.mode)) {
                throw new BackupError('permission-denied', 'Purchase token escrow ownership does not match.');
            }
            if (oldBinding && (oldBinding.owner !== owner || (oldBinding.retiredBy && oldBinding.retiredBy !== tokenHash))) {
                throw new BackupError('permission-denied', 'The previous subscription belongs to another purchase.');
            }
            const time = now();
            if (production && purchase && !binding) {
                const expected = notification?.resubscription;
                if (!purchase.inAppCheckout || expected) {
                    const expired = purchase.expiredHash && purchase.expiredHash !== tokenHash
                        ? (await transaction.get(tokenRef(purchase.expiredHash))).data() : null;
                    if ((notification && (!expected || expected.expiredHash !== purchase.expiredHash ||
                        expected.startedAtMs !== purchase.purchaseStartedAtMs)) ||
                        !matchesStoreResubscription(current, expired, owner, purchase, licenseEmailHash, time)) {
                        throw new BackupError('permission-denied', 'The previous Play subscription could not be confirmed.');
                    }
                } else if (purchase.externalOwner !== owner && !oldBinding) {
                    throw new BackupError('permission-denied', 'The Play purchase is not linked to this account.');
                }
            }

            const intents = retainedCheckoutIntents(current, time);
            const consumedIntent = production && !binding
                ? intents.find(intent => checkoutIntentMatches(intent, owner, purchase, licenseEmailHash, time)) : null;
            const firstCheckout = notification?.firstCheckout;
            if (firstCheckout && !binding) {
                if (!consumedIntent || consumedIntent.id !== firstCheckout.id ||
                    purchase.purchaseStartedAtMs !== firstCheckout.startedAtMs) {
                    throw new BackupError('failed-precondition', 'The first checkout intent is no longer valid.');
                }
            }
            const entitlements = Object.fromEntries(Object.entries(current.entitlements ?? {}).filter(([key, item]) =>
                HASH.test(key) && Number.isSafeInteger(item?.expiresAtMs) && item.expiresAtMs > time));
            if (purchase?.entitlement && purchase.entitlement.expiresAtMs > time) entitlements[tokenHash] = purchase.entitlement;
            else delete entitlements[tokenHash];
            if (prior) delete entitlements[purchase.linkedHash];
            if (Object.keys(entitlements).length > MAX_CURRENT_TOKENS) {
                throw new BackupError('resource-exhausted', 'Too many subscriptions are active.');
            }
            let cloudLifecycle = current.cloudLifecycle;
            const sameToken = cloudLifecycle?.tokenHash === tokenHash;
            const previouslyPaidCloud = current.entitlements?.[tokenHash]?.quotaBytes > 0;
            if (production && purchase?.cloudEvidence && (purchase.entitlement || sameToken || previouslyPaidCloud)) {
                const evidence = purchase.cloudEvidence;
                const replacedToken = cloudLifecycle?.tokenHash === purchase.linkedHash;
                if (!cloudLifecycle || sameToken || replacedToken || !Number.isSafeInteger(cloudLifecycle.expiresAtMs)
                    || evidence.expiresAtMs >= cloudLifecycle.expiresAtMs) {
                    cloudLifecycle = { tokenHash, productId: evidence.productId, basePlanId: evidence.basePlanId,
                        expiresAtMs: evidence.expiresAtMs, recoveryAllowed: evidence.recoveryAllowed,
                        checkedAtMs: time };
                }
            } else if (production && !purchase && sameToken) {
                // Play revoked or cannot find its previously bound Cloud purchase.
                cloudLifecycle = { ...cloudLifecycle, recoveryAllowed: false, checkedAtMs: time };
            }
            const remainingIntents = intents.filter(intent => intent.id !== consumedIntent?.id);
            transaction.set(account, { revision, entitlements,
                ...(cloudLifecycle ? { cloudLifecycle } : {}),
                ...(remainingIntents.length > 0 ? { checkoutIntents: remainingIntents } : {}) });
            const audience = licenseEmailHash === null ? { owner } : { owner, licenseEmailHash };
            transaction.set(token, purchase ? audience : { ...audience, invalidated: true });
            if (prior) transaction.set(prior, { owner, retiredBy: tokenHash });
            if (escrowDoc && protectedEscrow?.owner === owner &&
                protectedEscrow?.tokenHash === tokenHash &&
                protectedEscrow?.mode === settings.mode && purchase?.cloudEvidence) {
                // An encrypted, owner-scoped copy: no raw token in Firestore.
                transaction.set(escrowDoc, { ...protectedEscrow, checkedAtMs: time });
            }
            return purchase?.acknowledge === true && Object.hasOwn(entitlements, tokenHash);
        });
    }

    async function reconcile(owner, purchaseToken, licenseEmailHash = null, notification = null) {
        const tokenHash = hash(purchaseToken);
        const revision = await nextRevision(owner);
        let result;
        try {
            result = await play.get(purchaseToken);
        } catch (error) {
            if (!(error instanceof BackupError) || error.code !== 'not-found') throw error;
            await persist(owner, tokenHash, revision, null, licenseEmailHash);
            return;
        }
        const purchase = inspectPurchase(result, owner, settings, now());
        const expired = result.subscriptionState === 'SUBSCRIPTION_STATE_EXPIRED';
        if (notification?.revoked && !expired) {
            // A revoke event can precede its canonical Play update. Retry without granting from that snapshot.
            throw new BackupError('unavailable', 'Play has not confirmed that the subscription was revoked.');
        }
        if (expired && (notification?.revoked || (notification?.voidedOrderId != null &&
            notification.voidedOrderId === purchase.latestSuccessfulOrderId))) {
            await persist(owner, tokenHash, revision, null, licenseEmailHash);
            return;
        }
        if (purchase.linkedHash === tokenHash) throw new BackupError('data-loss', 'The Play subscription replacement is invalid.');
        let protectedEscrow = null;
        if (!notification?.readOnlyPlay && production && settings.tokenEscrowEnabled && purchase.cloudEvidence && tokenEscrow) {
            try {
                protectedEscrow = await tokenEscrow.encrypt({ purchaseToken, owner, tokenHash });
            } catch {
                // Never block a paid user's entitlement when KMS is unavailable.
                // Missing ciphertext MUST block future automatic deletion instead.
                protectedEscrow = null;
            }
        }
        const needsAcknowledgment = await persist(owner, tokenHash, revision, purchase, licenseEmailHash, protectedEscrow,
            notification);
        if (needsAcknowledgment && !notification?.readOnlyPlay) {
            try {
                await play.acknowledge(purchaseToken, purchase.purchasedProductId);
            } catch {
                throw new BackupError('unavailable', 'The purchase was recorded. Retry to confirm it with Play.');
            }
        }
        return { tokenHash, revision, price: purchase.replacementSourcePrice };
    }

    return {
        async requireCloudAccess(auth, operation) {
            const { owner } = authorizeAccount(auth);
            if (production) {
                const exit = (await db.doc(`gallipickAccountExitRequests/${owner}`).get()).data();
                if (exit && (exit.scope === 'ACCOUNT' ||
                    (exit.status !== 'COMPLETED' && exit.status !== 'RESUMED') ||
                    (exit.status === 'COMPLETED' && operation === 'write'))) {
                    throw new BackupError('permission-denied', 'Cloud access requires deletion to finish and fresh backup consent.');
                }
            }
            if (production && !settings.cloudEnabled) {
                throw new BackupError('failed-precondition', 'Production Cloud backup is unavailable.');
            }
            if (!production || !settings.retentionEnabled) return;
            if (operation !== 'read' && operation !== 'write') {
                throw new BackupError('invalid-argument', 'Unknown Cloud access operation.');
            }
            const [account, manual] = await Promise.all([
                ownerRef(owner).get(),
                settings.manualGrantsEnabled ? manualGrantRef(owner).get() : null,
            ]);
            const state = lifecycleForAccount(account.data());
            const grant = manualBenefit(manual?.data(), owner);
            if ((operation === 'read' && (state.mayBrowse && state.mayDownload ||
                    settings.cloudEnabled && grant?.mayReadCloud === true))
                || (operation === 'write' && (state.mayUpload ||
                    settings.cloudEnabled && grant?.mayUploadCloud === true))) return state;
            throw new BackupError('permission-denied', 'Cloud access is not allowed for the verified subscription state.');
        },

        authorizeBackup(auth) {
            const { owner } = authorizeAccount(auth);
            if (production && !settings.cloudEnabled) {
                throw new BackupError('failed-precondition', 'Production Cloud backup is unavailable.');
            }
            return owner;
        },

        async getPlan(auth, input) {
            const { owner } = authorizeAccount(auth);
            if (production && settings.enabled) await countProductionRequest(owner);
            const plan = await getPlanForOwner(owner);
            const canCount = plan.enabled && (!production || (plan.backupAvailable
                && input?.cloudProtocolVersion === PRODUCTION_BACKUP_PROTOCOL_VERSION));
            if (!canCount) return plan;
            const [breakdown, count] = await Promise.all([
                production && input?.includeUsageBreakdown === true && plan.cloudReadAllowed !== false
                    ? usageBreakdown(owner, plan.usedBytes) : {},
                input?.includeVerifiedCount === true ? countVerifiedMedia(owner) : undefined,
            ]);
            return { ...plan, ...breakdown, ...(count !== undefined ? { verifiedMediaCount: count } : {}) };
        },

        async prepareFirstCheckoutIntent(auth, input) {
            const { owner, licenseEmailHash } = authorizeAccount(auth);
            if (!production || !settings.enabled) {
                throw new BackupError('failed-precondition', 'First checkout recovery is unavailable.');
            }
            const { productId, basePlanId } = input ?? {};
            if (!settings.products.some(plan => plan.productId === productId && plan.basePlanId === basePlanId)) {
                throw new BackupError('invalid-argument', 'A currently offered subscription plan is required.');
            }
            await countProductionRequest(owner);
            return db.runTransaction(async transaction => {
                const ref = ownerRef(owner);
                const [account, exit] = await Promise.all([transaction.get(ref),
                    transaction.get(db.doc(`gallipickAccountExitRequests/${owner}`))]);
                const current = account.data() ?? { revision: 0, entitlements: {} };
                const createdAtMs = now();
                if (billingReconciliationBlocked(exit.data()) || productionBenefits(current, createdAtMs).adsRemoved) {
                    throw new BackupError('failed-precondition', 'This account cannot start a first checkout.');
                }
                const { checkoutIntent, checkoutIntents, ...accountState } = current;
                const intents = retainedCheckoutIntents({ checkoutIntent, checkoutIntents }, createdAtMs);
                const active = intents.filter(intent => intent.expiresAtMs > createdAtMs);
                const previous = active.find(intent => intent.productId === productId && intent.basePlanId === basePlanId &&
                    intent.mode === settings.mode && intent.licenseEmailHash === licenseEmailHash);
                if (previous) {
                    return { checkoutIntentId: previous.id, expiresAtMs: previous.expiresAtMs };
                }
                if (active.length >= CHECKOUT_INTENT_LIMIT) {
                    throw new BackupError('resource-exhausted', 'Too many checkouts are already prepared for this account.');
                }
                const id = randomBytes(24).toString('base64url');
                const expiresAtMs = createdAtMs + CHECKOUT_INTENT_TTL_MS;
                transaction.set(ref, { ...accountState, checkoutIntents: [...intents, { id, productId, basePlanId,
                    mode: settings.mode, licenseEmailHash, createdAtMs, expiresAtMs }] });
                return { checkoutIntentId: id, expiresAtMs };
            });
        },

        async verify(auth, input) {
            const { owner, licenseEmailHash } = authorizeAccount(auth);
            if (!settings.enabled) throw new BackupError('failed-precondition', 'Play billing is disabled.');
            const purchaseToken = input?.purchaseToken;
            if (typeof purchaseToken !== 'string' || !PURCHASE_TOKEN.test(purchaseToken)) {
                throw new BackupError('invalid-argument', 'A valid Play purchase token is required.');
            }
            if (production) await countProductionRequest(owner);
            const checkedSource = await reconcile(owner, purchaseToken, licenseEmailHash);
            return getPlanForOwner(owner, input?.cloudProtocolVersion === PRODUCTION_BACKUP_PROTOCOL_VERSION
                ? checkedSource : undefined);
        },

        // Invoke only from the dedicated Play Pub/Sub subscription or authenticated Play catch-up.
        async reconcileNotification(notification, { readOnlyPlay = false } = {}) {
            if (!settings.enabled || notification?.packageName !== PLAY_BILLING_PACKAGE) return false;
            const subscription = notification.subscriptionNotification;
            const voided = notification.voidedPurchaseNotification;
            const token = subscription?.purchaseToken
                ?? (voided?.productType === VOIDED_SUBSCRIPTION ? voided.purchaseToken : null);
            if (typeof token !== 'string' || !PURCHASE_TOKEN.test(token)) return false;
            const binding = (await tokenRef(hash(token)).get()).data();
            if (binding?.retiredBy || binding?.invalidated) return false;
            const revoked = subscription?.notificationType === SUBSCRIPTION_REVOKED;
            const voidedOrderId = !subscription && voided?.refundType === FULL_REFUND &&
                typeof voided.orderId === 'string' && PLAY_ORDER_ID.test(voided.orderId) ? voided.orderId : null;
            // Invalidate only previously bound receipts. An unknown token may link a different purchase.
            if (!binding && (revoked || voidedOrderId !== null)) return false;
            let owner = binding?.owner;
            let licenseEmailHash = binding?.licenseEmailHash;
            let firstCheckout = null;
            let resubscription = null;
            if (owner == null) {
                let purchase;
                try {
                    purchase = await play.get(token);
                } catch (error) {
                    if (error instanceof BackupError && error.code === 'not-found') return false;
                    throw error;
                }
                if (production) {
                    // The matching profile can still reconcile a token bound to its own ledger.
                    if ((purchase?.testPurchase != null) !== (settings.mode === 'license-test')) return false;
                    const prior = purchase?.linkedPurchaseToken;
                    if (purchase?.outOfAppPurchaseContext != null) {
                        if (prior != null || subscription?.notificationType !== SUBSCRIPTION_PURCHASED) return false;
                        const expiredHash = expiredPurchaseHash(purchase);
                        if (!expiredHash || expiredHash === hash(token)) return false;
                        const expired = (await tokenRef(expiredHash).get()).data();
                        owner = expired?.owner;
                        licenseEmailHash = expired?.licenseEmailHash ?? null;
                        const externalOwner = purchase.externalAccountIdentifiers?.obfuscatedExternalAccountId;
                        if (typeof owner !== 'string' || !HASH.test(owner) ||
                            (externalOwner != null && externalOwner !== owner)) return false;
                        const account = (await ownerRef(owner).get()).data();
                        const time = now();
                        const inspected = inspectPurchase(purchase, owner, settings, time);
                        if (!matchesStoreResubscription(account, expired, owner, inspected, licenseEmailHash, time)) return false;
                        resubscription = { expiredHash, startedAtMs: inspected.purchaseStartedAtMs };
                    } else if (typeof prior === 'string' && PURCHASE_TOKEN.test(prior)) {
                        const priorBinding = (await tokenRef(hash(prior)).get()).data();
                        owner = priorBinding?.owner;
                        licenseEmailHash = priorBinding?.licenseEmailHash;
                    } else {
                        if (prior != null || subscription?.notificationType !== SUBSCRIPTION_PURCHASED) return false;
                        const ids = purchase?.externalAccountIdentifiers;
                        owner = ids?.obfuscatedExternalAccountId;
                        const intentId = ids?.obfuscatedExternalProfileId;
                        if (typeof owner !== 'string' || !HASH.test(owner) || typeof intentId !== 'string' ||
                            !CHECKOUT_INTENT_ID.test(intentId)) return false;
                        const account = (await ownerRef(owner).get()).data();
                        const intent = retainedCheckoutIntents(account ?? {}, now()).find(item => item.id === intentId);
                        if (!intent) return false;
                        licenseEmailHash = intent.licenseEmailHash;
                        const inspected = inspectPurchase(purchase, owner, settings, now());
                        if (!checkoutIntentMatches(intent, owner, inspected, licenseEmailHash, now())) return false;
                        firstCheckout = { id: intent.id, startedAtMs: inspected.purchaseStartedAtMs };
                    }
                } else {
                    owner = purchase?.externalAccountIdentifiers?.obfuscatedExternalAccountId;
                }
            }
            const licenseEmailAllowed = settings.mode === 'license-test' && allowedEmailHashes.has(licenseEmailHash);
            if (typeof owner !== 'string' || !HASH.test(owner)
                || (settings.mode !== 'live' && !allowedOwners.has(owner) && !licenseEmailAllowed)) return false;
            if (production) {
                const exit = (await db.doc(`gallipickAccountExitRequests/${owner}`).get()).data();
                if (billingReconciliationBlocked(exit)) return false;
            }
            // Re-fetch after reserving the revision. The notification is only a refresh signal.
            await reconcile(owner, token, licenseEmailAllowed ? licenseEmailHash : null,
                { revoked, voidedOrderId, readOnlyPlay, firstCheckout, resubscription });
            return true;
        },

        // Read this in the same transaction as new reservations and before any writes.
        async uploadQuota(transaction, owner, ownerLimit) {
            if (production && !settings.cloudEnabled) return 0;
            if (production) {
                const exit = (await transaction.get(db.doc(`gallipickAccountExitRequests/${owner}`))).data();
                if (exit && (exit.status !== 'RESUMED' ||
                    exit.scope === 'ACCOUNT')) return 0;
            }
            if (!Number.isSafeInteger(ownerLimit) || ownerLimit < 0) {
                throw new BackupError('failed-precondition', 'The backup allocation limit is invalid.');
            }
            if (!settings.enabled) return ownerLimit;
            const account = (await transaction.get(ownerRef(owner))).data();
            if (production) {
                const manual = settings.manualGrantsEnabled
                    ? (await transaction.get(manualGrantRef(owner))).data() : null;
                const grant = manualBenefit(manual, owner);
                const entitlementQuota = productionBenefits(account).quotaBytes;
                const manualQuota = settings.cloudEnabled ? grant?.quotaBytes ?? 0 : 0;
                return Math.min(Math.max(entitlementQuota, manualQuota), ownerLimit);
            }
            const plan = currentPlan(account, settings.products, now());
            return plan ? Math.min(plan.quotaBytes, ownerLimit) : 0;
        },
    };
}
