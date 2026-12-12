import { initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { FieldPath, getFirestore } from 'firebase-admin/firestore';
import { getStorage } from 'firebase-admin/storage';
import { HttpsError, onCall } from 'firebase-functions/v2/https';
import { onMessagePublished } from 'firebase-functions/v2/pubsub';
import { onSchedule } from 'firebase-functions/v2/scheduler';
import { authorize, BackupError, createBackupService, PILOT_MAX_OWNER_FILES, PRODUCTION_MAX_OWNER_FILES,
    productionBackupPlan, PRODUCTION_BACKUP_PREFIXES,
    PRODUCTION_BACKUP_PROTOCOL_VERSION } from './backup.js';
import { pilotSettings, requirePrivateBucket } from './pilot.js';
import { billingSettings, createBillingService, PILOT_ACCOUNT_QUOTA_BYTES, PRODUCTION_PROJECT,
    productionBillingProfiles, productionBillingProfileForAccount, reconcileRecentVoidedSubscriptions } from './cloud-billing.js';
import { createPlaySubscriptions } from './play-subscriptions.js';
import { createKmsPurchaseTokenEscrow } from './play-token-escrow.js';
import { PRODUCTION_CLOUD_MAX_BYTES } from './monetization-entitlements.js';
import { createSecretCloud } from './secret-cloud.js';
import { createResumableBackupService } from './resumable-backup.js';
import { cloudOperationAccess, firstCheckoutAvailable } from './cloud-api-access.js';
import { createAccountExitService, mayProcessBackupAfterAccountExit } from './account-exit.js';
import { createAdminOverviewService } from './admin-overview.js';
import { createAdminMembersService } from './admin-members.js';
import { createAdminManualGrantService } from './admin-manual-grants.js';
import { createAdminDeletionReviewService } from './admin-deletion-review.js';
import { createCloudPurgeReviewService } from './cloud-expiry-purge-review.js';
import { createCloudPlayExpiryRecheckService } from './cloud-play-expiry-recheck.js';
import { productionPlayRecheckAllowed, PLAY_RECHECK_SCHEDULE,
    PLAY_RECHECK_MAX_PER_MODE } from './cloud-play-recheck-runner.js';

const app = initializeApp();
const project = app.options.projectId ?? process.env.GCLOUD_PROJECT ?? process.env.GOOGLE_CLOUD_PROJECT;
const production = project === PRODUCTION_PROJECT;
const options = {
    region: 'asia-northeast3',
    serviceAccount: production ? 'gallipick-billing@gallipick-production.iam.gserviceaccount.com'
        : 'gallipick-backup@gallipick-dev.iam.gserviceaccount.com',
    maxInstances: 2,
    concurrency: 4,
    timeoutSeconds: 120,
};
// Keep the Android rollout separate from admin web and server-to-server triggers.
const androidCallableOptions = {
    ...options,
    enforceAppCheck: process.env.GALLIPICK_ANDROID_APP_CHECK_ENFORCE === 'true',
};
const topic = production ? 'gallipick-play-rtdn-production' : 'gallipick-play-rtdn-test';
const PRODUCTION_BACKUP_BUCKET = 'gallipick-production.firebasestorage.app';
const RESUMABLE_PROTOCOL_VERSION = 2;

function accountExitService() {
    if (!production) throw new BackupError('failed-precondition', 'Account deletion is only supported in production.');
    return createAccountExitService({
        db: getFirestore(app),
        authAdmin: getAuth(app),
        getBucket: () => checkedBucket(PRODUCTION_BACKUP_BUCKET, true),
        project, rolloutEnv: process.env,
    });
}

async function checkedBucket(bucketName, allowLegacyRegional = false) {
    const bucket = getStorage(app).bucket(bucketName);
    const [metadata] = await bucket.getMetadata();
    requirePrivateBucket(metadata, { allowLegacyRegional });
    return bucket;
}

function billingProfileForAccount(auth) {
    if (!production) return undefined;
    return productionBillingProfileForAccount(productionBillingProfiles(project, process.env), auth);
}

function billingProfilesForWorkers() {
    if (!production) return [undefined];
    const { primary, ownerTest } = productionBillingProfiles(project, process.env);
    return ownerTest ? [primary, ownerTest] : [primary];
}

function services(privateVault, productionSettings) {
    const db = getFirestore(app);
    if (production) {
        const settings = productionSettings;
        const tokenEscrow = settings.tokenEscrowEnabled
            ? createKmsPurchaseTokenEscrow({
                project, mode: settings.mode,
                keyResource: process.env.GALLIPICK_PRODUCTION_PLAY_TOKEN_KMS_KEY,
            }) : null;
        const billing = createBillingService({
            db, settings, play: createPlaySubscriptions(), tokenEscrow,
        });
        if (!settings.cloudEnabled) return { billing };

        const uploadsPaused = process.env.GALLIPICK_PRODUCTION_CLOUD_UPLOADS_PAUSED !== 'false';
        const getBucket = () => checkedBucket(PRODUCTION_BACKUP_BUCKET, true);
        const backup = createBackupService({ db, getBucket, uploadQuota: billing.uploadQuota,
            ownerLimit: PRODUCTION_CLOUD_MAX_BYTES, uploadsPaused, privateVault,
            production: { namespace: settings.backupNamespace, maxOriginalBytes: settings.maxOriginalBytes,
                authorizeOwner: billing.authorizeBackup, catalogDocumentId: FieldPath.documentId() },
        });
        const scope = settings.backupNamespace;
        const objectPrefix = PRODUCTION_BACKUP_PREFIXES[scope];
        return scopedBackup({ db, backup, billing, scope, objectPrefix, privateVault,
            authorizeOwner: billing.authorizeBackup, ownerLimit: PRODUCTION_CLOUD_MAX_BYTES,
            checkQuotaOnPublish: true,
            maxOwnerFiles: PRODUCTION_MAX_OWNER_FILES, getBucket, uploadsPaused,
            rollout: { objectPrefix, maxOriginalBytes: settings.maxOriginalBytes, uploadsPaused, getBucket },
        });
    }
    const settings = pilotSettings(project, process.env);
    const billing = createBillingService({ db, pilotUsers: settings.users, settings: billingSettings(project, process.env),
        play: createPlaySubscriptions() });
    const getBucket = () => checkedBucket(settings.bucketName);
    const backup = createBackupService({ db, pilotUsers: settings.users, uploadQuota: billing.uploadQuota,
        uploadsPaused: settings.uploadsPaused, privateVault, getBucket });
    return scopedBackup({ db, backup, billing, scope: 'gallipickBackup', objectPrefix: 'cloud02/users', privateVault,
        authorizeOwner: auth => authorize(auth, settings.users), ownerLimit: PILOT_ACCOUNT_QUOTA_BYTES,
        maxOwnerFiles: PILOT_MAX_OWNER_FILES, getBucket, uploadsPaused: settings.uploadsPaused,
        globalAllocation: { path: 'gallipickBackupControl/pilot', byteLimit: 2 * PILOT_ACCOUNT_QUOTA_BYTES, fileLimit: 500 },
    });
}

function scopedBackup({ db, backup, billing, scope, objectPrefix, privateVault, authorizeOwner, ownerLimit,
    maxOwnerFiles, getBucket, uploadsPaused, rollout, globalAllocation, checkQuotaOnPublish = false }) {
    const resumablePaused = uploadsPaused || process.env.GALLIPICK_RESUMABLE_UPLOADS_PAUSED !== 'false';
    const resumable = process.env.GALLIPICK_RESUMABLE_ENABLED === 'true' ? createResumableBackupService({
        db, getBucket, authorizeOwner, objectPrefix, privateVault, ownerLimit, maxOwnerFiles, globalAllocation,
        uploadQuota: billing.uploadQuota, allocationCollection: `${scope}Accounts`,
        catalogCollection: `${scope}${privateVault ? 'Vault' : ''}ResumableAccounts`,
        catalogDocumentId: FieldPath.documentId(), uploadsPaused: resumablePaused,
        checkQuotaOnPublish,
        mayProcessOwner: production ? (transaction, owner) =>
            mayProcessBackupAfterAccountExit(db, transaction, owner) : undefined,
    }) : undefined;
    const vault = privateVault ? createSecretCloud({ db, authorizeOwner, backup, resumable,
        credentialCollection: `${scope}VaultCredentials` }) : undefined;
    return { backup, billing, vault, resumable, resumablePaused, uploadsPaused, rollout, getBucket };
}

async function billingPlan(plan, data, configured, auth) {
    const { resumable, resumablePaused, rollout, uploadsPaused, getBucket } = configured;
    const protocolVersion = data?.cloudProtocolVersion;
    let available = production ? productionBackupPlan(plan, protocolVersion, rollout)
        : (uploadsPaused ? { ...plan, uploadAllowed: false } : plan);
    let writableBucket = true;
    if ((available.cloudCheckoutAllowed || (resumable && !resumablePaused)) && getBucket) {
        try {
            await getBucket();
        } catch {
            writableBucket = false;
            if (production) {
                available = productionBackupPlan(plan, protocolVersion, { ...rollout, uploadsPaused: true });
            }
        }
    }
    if (!resumable || data?.acceptsResumableTransfers !== true || (production && !available.backupAvailable)) {
        return available;
    }
    const { verifiedMediaCount, ...included } = available;
    const modernCount = Number.isSafeInteger(verifiedMediaCount) && data?.includeVerifiedCount === true
        && (!production || included.cloudReadAllowed !== false)
        ? await resumable.countVerifiedMedia(auth) : null;
    const total = modernCount === null ? null : verifiedMediaCount + modernCount;
    return { ...included,
        ...(total !== null && total < PRODUCTION_MAX_OWNER_FILES ? { verifiedMediaCount: total } : {}),
        supportsResumableTransfers: true,
        resumableUploadAllowed: !resumablePaused && writableBucket && included.quotaBytes > 0
            && included.usedBytes <= included.quotaBytes
            && (!production || included.cloudLifecycleState == null || included.cloudLifecycleState === 'PAID') };
}

function endpoint(operation, billingRequest = false) {
    const callOptions = production && operation === 'finish'
        ? { ...androidCallableOptions, timeoutSeconds: 540 } : androidCallableOptions;
    return onCall(callOptions, async request => {
        try {
            if (!request.auth) throw new BackupError('unauthenticated', 'Sign in to start a backup.');
            const configured = services(false, billingProfileForAccount(request.auth));
            const { backup, billing, resumable } = configured;
            const protocolVersion = request.data?.cloudProtocolVersion;
            if (billingRequest) {
                if (production) await accountExitService().assertActive(request.auth, 'read');
                if (!production) await backup.countBillingRequest(request.auth);
                return await billingPlan(await billing[operation](request.auth, request.data), request.data, configured, request.auth);
            }
            const protocol = protocolVersion === RESUMABLE_PROTOCOL_VERSION ? resumable
                : (!production || protocolVersion === PRODUCTION_BACKUP_PROTOCOL_VERSION) ? backup : undefined;
            if (typeof protocol?.[operation] !== 'function') {
                throw new BackupError('failed-precondition', 'Cloud backup is unavailable.');
            }
            if (production) {
                const access = cloudOperationAccess(operation);
                if (!access) throw new BackupError('invalid-argument', 'The Cloud operation is unsupported.');
                await accountExitService().assertActive(request.auth, access);
                await billing.requireCloudAccess(request.auth, access);
            }
            return await protocol[operation](request.auth, request.data);
        } catch (error) {
            if (error instanceof BackupError) throw new HttpsError(error.code, error.message, error.details);
            // Provider errors can include request details and signed capabilities.
            throw new HttpsError('unavailable', 'Backup is temporarily unavailable.');
        }
    });
}

export const beginBackup = endpoint('begin');
export const finishBackup = endpoint('finish');
export const listBackups = endpoint('list');
export const getBackupDownload = endpoint('download');
export const getBackupPart = endpoint('getPart');
export const getBackupStatus = endpoint('status');
export const getCloudPlan = endpoint('getPlan', true);

export const prepareFirstCloudCheckout = onCall(androidCallableOptions, async request => {
    try {
        if (!request.auth) throw new BackupError('unauthenticated', 'Sign in before starting checkout.');
        if (!production) throw new BackupError('failed-precondition', 'Production checkout is unavailable.');
        await accountExitService().assertActive(request.auth, 'read');
        const configured = services(false, billingProfileForAccount(request.auth));
        const plan = await billingPlan(await configured.billing.getPlan(request.auth), request.data, configured, request.auth);
        if (!firstCheckoutAvailable(plan, request.data)) {
            throw new BackupError('failed-precondition', 'Cloud checkout is unavailable.');
        }
        return await configured.billing.prepareFirstCheckoutIntent(request.auth, request.data);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
        throw new HttpsError('unavailable', 'Cloud checkout is temporarily unavailable.');
    }
});
export const verifyCloudSubscription = endpoint('verify', true);

export const secretCloud = onCall({ ...androidCallableOptions, timeoutSeconds: 540 }, async request => {
    try {
        if (!request.auth) throw new BackupError('unauthenticated', 'Sign in to use secret cloud.');
        const version = request.data?.cloudProtocolVersion;
        if (production && version !== PRODUCTION_BACKUP_PROTOCOL_VERSION && version !== RESUMABLE_PROTOCOL_VERSION) {
            throw new BackupError('failed-precondition', 'Secret cloud is unavailable.');
        }
        const { vault, billing } = services(true, billingProfileForAccount(request.auth));
        if (!vault) throw new BackupError('failed-precondition', 'Secret cloud is unavailable.');
        if (production) {
            const access = cloudOperationAccess(request.data?.action, true);
            if (!access) throw new BackupError('invalid-argument', 'The secret Cloud operation is unsupported.');
            if (access !== 'revoke') await billing.requireCloudAccess(request.auth, access);
        }
        return await vault.handle(request.auth, request.data);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message, error.details);
        throw new HttpsError('unavailable', 'Secret cloud is temporarily unavailable.');
    }
});


// Deletion requests are blocked unless the recovery worker is explicitly enabled.
// The worker never starts from a mobile client or an authenticated HTTP endpoint.
export const requestAccountExit = onCall(androidCallableOptions, async request => {
    try {
        if (!production || process.env.GALLIPICK_ACCOUNT_EXIT_ENABLED !== 'true' ||
            process.env.GALLIPICK_ACCOUNT_EXIT_WORKER_ENABLED !== 'true') {
            throw new BackupError('failed-precondition', 'Account deletion is not ready for processing.');
        }
        return await accountExitService().request(request.auth, request.data);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
        throw new HttpsError('unavailable', 'Unable to request account deletion.');
    }
});

export const resumeCloudAfterDeletion = onCall(androidCallableOptions, async request => {
    try {
        if (!production || process.env.GALLIPICK_ACCOUNT_EXIT_ENABLED !== 'true') {
            throw new BackupError('failed-precondition', 'Cloud backup reactivation is unavailable.');
        }
        return await accountExitService().resumeCloudBackup(request.auth, request.data);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
        throw new HttpsError('unavailable', 'Unable to reactivate Cloud backups.');
    }
});

export const getAccountExitStatus = onCall(androidCallableOptions, async request => {
    try {
        if (!production) throw new BackupError('failed-precondition', 'Account deletion is unavailable.');
        return await accountExitService().status(request.auth);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
        throw new HttpsError('unavailable', 'Unable to retrieve account deletion status.');
    }
});

// This scans for due records but NEVER enqueues or executes any deletion.
// Purchase-token hashes cannot be used to query Google Play; a separate
// fresh Play check is required before a destructive purge can be authorized.
export const reviewCloudExpiryPurges = onSchedule({
    ...options, schedule: 'every 12 hours', maxInstances: 1, concurrency: 1, timeoutSeconds: 120,
}, async () => {
    if (!production || process.env.GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED !== 'true' ||
        process.env.GALLIPICK_CLOUD_PURGE_REVIEW_ENABLED !== 'true') return;
    const service = createCloudPurgeReviewService({
        db: getFirestore(app), project,
    });
    const result = await service.review({ maximumPerMode: 10 });
    if (result.needsPlayRecheck > 0) {
        console.warn('Cloud purge candidates await independent Google Play verification.', {
            count: result.needsPlayRecheck,
        });
    }
});

// This rechecks subscription expiry against Google Play and outputs COUNTS only.
// It creates no deletion request, does not modify Firestore and never touches
// Storage. KMS and Play calls are disabled until all opt-in gates are set.
export const recheckCloudExpiryWithPlay = onSchedule({
    ...options, schedule: PLAY_RECHECK_SCHEDULE,
    maxInstances: 1, concurrency: 1, timeoutSeconds: 120,
}, async () => {
    if (!productionPlayRecheckAllowed(project, process.env)) return;
    const keyResource = process.env.GALLIPICK_PRODUCTION_PLAY_TOKEN_KMS_KEY;
    const vaults = {
        live: createKmsPurchaseTokenEscrow({ project, mode: 'live', keyResource }),
        'license-test': createKmsPurchaseTokenEscrow({ project, mode: 'license-test', keyResource }),
    };
    const service = createCloudPlayExpiryRecheckService({
        db: getFirestore(app), project, vaults,
        play: createPlaySubscriptions(),
    });
    const result = await service.review({ maximumPerMode: PLAY_RECHECK_MAX_PER_MODE });
    // No raw provider response, ciphertext, UID, email, or purchase token.
    if (result.scanned) console.info('Play subscription expiry reviewed without deleting originals.', {
        scanned: result.scanned, statusCounts: result.statuses, deletionExecuted: false,
    });
});

export const processAccountExits = onSchedule({
    ...options, schedule: 'every 15 minutes', timeoutSeconds: 540, memory: '512MiB',
    serviceAccount: production ? 'gallipick-account-exit@gallipick-production.iam.gserviceaccount.com'
        : options.serviceAccount,
    maxInstances: 1, concurrency: 1,
}, async () => {
    if (!production || process.env.GALLIPICK_ACCOUNT_EXIT_WORKER_ENABLED !== 'true') return;
    const result = await accountExitService().processDue({ maximumAccounts: 3 });
    if (result.outcomes.some(item => item.status === 'RETRY' || item.status === 'MANUAL_REVIEW')) {
        console.warn('An account exit requires retry or manual review.', {
            processed: result.processed,
            failures: result.outcomes.filter(item => item.status === 'RETRY' || item.status === 'MANUAL_REVIEW').length,
        });
    }
});

// Read-only admin access. A Firebase custom claim alone is insufficient:
// the signed-in Google UID must also match a server-side hashed allowlist.
export const getAdminOverview = onCall({ ...options, maxInstances: 2, concurrency: 4 }, async request => {
    try {
        const service = createAdminOverviewService({
            db: getFirestore(app), project,
            allowedUidHashes: process.env.GALLIPICK_ADMIN_ALLOWED_UID_HASHES,
        });
        return await service.overview(request.auth);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
        throw new HttpsError('unavailable', 'GalliPick admin overview is temporarily unavailable.');
    }
});

// Membership and verified benefits are read from Firebase Auth / server-side
// billing only, never from client-selected Firestore document paths.
export const getAdminMembers = onCall({ ...options, maxInstances: 2, concurrency: 4 }, async request => {
    try {
        const service = createAdminMembersService({
            db: getFirestore(app), authAdmin: getAuth(app), project,
            allowedUidHashes: process.env.GALLIPICK_ADMIN_ALLOWED_UID_HASHES,
        });
        return await service.list(request.auth, request.data);
    } catch (error) {
        if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
        throw new HttpsError('unavailable', 'GalliPick member records are temporarily unavailable.');
    }
});

// Staff-issued temporary access is a separate, audited record. No Google Play
// subscription, purchase token or billing entitlement is edited by this API.
function manualGrantService() {
    return createAdminManualGrantService({
        db: getFirestore(app), project,
        allowedUidHashes: process.env.GALLIPICK_ADMIN_ALLOWED_UID_HASHES,
        enabled: process.env.GALLIPICK_ADMIN_MANUAL_GRANTS_ENABLED === 'true',
    });
}

function manualGrantCall(operation) {
    return onCall({ ...options, maxInstances: 2, concurrency: 4 }, async request => {
        try {
            return await manualGrantService()[operation](request.auth, request.data);
        } catch (error) {
            if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
            throw new HttpsError('unavailable', 'Manual access management is temporarily unavailable.');
        }
    });
}

export const getAdminManualGrant = manualGrantCall('read');
export const issueAdminManualGrant = manualGrantCall('issue');
export const revokeAdminManualGrant = manualGrantCall('revoke');

// Operators can review existing user-initiated deletion requests and preview
// expiry candidates. Retrying a previously failed job is gated and audited;
// the UI cannot create new deletion requests or execute bulk purges.
function deletionAdminService() {
    return createAdminDeletionReviewService({
        db: getFirestore(app), project,
        allowedUidHashes: process.env.GALLIPICK_ADMIN_ALLOWED_UID_HASHES,
        retryEnabled: process.env.GALLIPICK_ADMIN_EXIT_RETRY_ENABLED === 'true',
        workerEnabled: process.env.GALLIPICK_ACCOUNT_EXIT_WORKER_ENABLED === 'true',
    });
}
function deletionAdminCall(operation) {
    return onCall({ ...options, maxInstances: 2, concurrency: 4 }, async request => {
        try {
            return await deletionAdminService()[operation](request.auth, request.data);
        } catch (error) {
            if (error instanceof BackupError) throw new HttpsError(error.code, error.message);
            throw new HttpsError('unavailable', 'Deletion administration is temporarily unavailable.');
        }
    });
}

export const getAdminDeletionReviews = deletionAdminCall('list');
export const previewAdminExpiryPurge = deletionAdminCall('preview');
export const retryAdminFailedDeletion = deletionAdminCall('retry');

export const processResumableBackups = onSchedule({
    ...options, schedule: 'every 2 minutes', timeoutSeconds: 170, memory: '512MiB', maxInstances: 1, concurrency: 1,
}, async () => {
    if (process.env.GALLIPICK_RESUMABLE_ENABLED !== 'true') return;
    const profiles = billingProfilesForWorkers();
    const timeBudgetMs = Math.floor(65_000 / profiles.length);
    for (const settings of profiles) {
        for (const privateVault of [false, true]) {
            const result = await services(privateVault, settings).resumable?.processPending({ timeBudgetMs });
            if (result?.failures) {
                console.warn('A resumable backup worker pass will retry.', { failures: result.failures });
            }
        }
    }
});

export const reconcileVoidedCloudSubscriptions = onSchedule({
    ...options, schedule: 'every 15 minutes', maxInstances: 1, concurrency: 1,
}, async () => {
    if (!production) return;
    const settings = billingProfilesForWorkers().filter(profile => profile.enabled);
    if (settings.length === 0) return;
    const result = await reconcileRecentVoidedSubscriptions({
        play: createPlaySubscriptions(),
        billingServices: settings.map(profile => services(false, profile).billing),
    });
    if (result.retryNeeded) console.warn('A Play voided purchase scan will retry.', result);
});

export const refreshCloudSubscription = onMessagePublished({ ...options, topic, retry: true },
    async event => {
        let message;
        try { message = event.data.message.json; } catch { return; }
        try {
            for (const settings of billingProfilesForWorkers()) {
                if (await services(false, settings).billing.reconcileNotification(message)) break;
            }
        } catch (error) {
            if (error instanceof BackupError && !['unavailable', 'aborted'].includes(error.code)) return;
            throw new Error('The Play subscription could not be refreshed.');
        }
    });
