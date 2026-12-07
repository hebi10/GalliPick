import assert from 'node:assert/strict';
import test from 'node:test';
import { GoogleAuth } from 'google-auth-library';
import { createPlaySubscriptions } from './play-subscriptions.js';

test('uses the runtime identity with the Android Publisher scope', async t => {
    const publisher = { request: t.mock.fn(async () => ({ data: { verified: true } })) };
    const getClient = t.mock.method(GoogleAuth.prototype, 'getClient', async function () {
        assert.deepEqual(this.scopes, ['https://www.googleapis.com/auth/androidpublisher']);
        return publisher;
    });

    assert.deepEqual(await createPlaySubscriptions().get('synthetic-token'), { verified: true });
    assert.equal(getClient.mock.callCount(), 1);
    assert.equal(publisher.request.mock.callCount(), 1);
});

test('uses the fixed GalliPick package for subscriptions v2 lookups and server acknowledgement', async () => {
    const requests = [];
    const play = createPlaySubscriptions(async () => ({ async request(options) {
        requests.push(options);
        return { data: { verified: true } };
    } }));
    const token = 'synthetic/test+token';
    assert.deepEqual(await play.get(token), { verified: true });
    await play.acknowledge(token, 'cloud_test');
    const root = 'https://androidpublisher.googleapis.com/androidpublisher/v3/applications/com.hebi.gallipick/purchases';
    assert.deepEqual(requests, [
        { method: 'GET', url: `${root}/subscriptionsv2/tokens/synthetic%2Ftest%2Btoken`, timeout: 10_000 },
        { method: 'POST', data: {}, url: `${root}/subscriptions/cloud_test/tokens/synthetic%2Ftest%2Btoken:acknowledge`, timeout: 10_000 },
    ]);
});

test('does not expose upstream token-bearing request details in a Play error', async () => {
    const token = 'synthetic-provider-failure-token';
    const play = createPlaySubscriptions(async () => ({ async request({ url }) {
        throw Object.assign(new Error(url), { response: { status: 503 } });
    } }));
    await assert.rejects(play.get(token), error => error.code === 'unavailable' && !error.message.includes(token));
});

test('identifies a permanently unavailable subscription only on Play lookups', async () => {
    const play = createPlaySubscriptions(async () => ({ async request({ url }) {
        throw Object.assign(new Error(url), { response: { status: 410 } });
    } }));
    const token = 'synthetic-permanently-invalid-token';
    await assert.rejects(play.get(token), error => error.code === 'not-found' && !error.message.includes(token));
    await assert.rejects(play.acknowledge(token, 'cloud_test'), error => error.code === 'failed-precondition');
});

test('lists bounded voided purchases for the GalliPick package without Play mutations', async () => {
    const requests = [];
    const purchase = { orderId: 'GPA.1111-2222-3333-44444..0' };
    const play = createPlaySubscriptions(async () => ({ async request(options) {
        requests.push(options);
        return { data: { voidedPurchases: [purchase], tokenPagination: { nextPageToken: 'next-page' } } };
    } }));
    const endTimeMs = Date.now();
    const startTimeMs = endTimeMs - 1000;
    assert.deepEqual(await play.listVoidedSubscriptions({ startTimeMs, endTimeMs, maxResults: 20, pageToken: 'cursor' }),
        { purchases: [purchase], nextPageToken: 'next-page' });
    await assert.rejects(() => play.listVoidedSubscriptions({ startTimeMs: endTimeMs, endTimeMs, maxResults: 20 }),
        error => error.code === 'invalid-argument');
    await assert.rejects(() => play.listVoidedSubscriptions({ startTimeMs, endTimeMs, maxResults: 1000 }),
        error => error.code === 'invalid-argument');
    assert.deepEqual(requests, [{ method: 'GET',
        url: 'https://androidpublisher.googleapis.com/androidpublisher/v3/applications/com.hebi.gallipick/purchases/voidedpurchases',
        params: { startTime: startTimeMs, endTime: endTimeMs, maxResults: 20, token: 'cursor', type: 1,
            includeQuantityBasedPartialRefund: false }, timeout: 10_000 }]);
});
