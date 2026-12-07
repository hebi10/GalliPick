import assert from 'node:assert/strict';
import test from 'node:test';
import {
  PRODUCT_PRICE_POLICY, REQUIRED_FUNCTIONS,
  evaluatePlaySubscription, evaluateCloudFunction, evaluateCheckoutReadiness,
} from './gallipick_checkout_readiness.mjs';

const PACKAGE = 'com.hebi.gallipick';
const PROJECT = 'gallipick-production';
const REGION = 'asia-northeast3';

const validPlan = (id, price, { state = 'ACTIVE', available = true } = {}) => ({
  basePlanId: id,
  state,
  autoRenewingBasePlanType: { billingPeriodDuration: id === 'monthly' ? 'P1M' : 'P1Y' },
  regionalConfigs: [{ regionCode: 'KR', newSubscriberAvailability: available,
    price: { currencyCode: 'KRW', units: String(price), nanos: 0 } }],
  otherRegionsConfig: { newSubscriberAvailability: false },
});

function subscription(productId, overrides = {}) {
  const pricing = PRODUCT_PRICE_POLICY[productId];
  const plans = Object.entries(pricing).map(([id, price]) => validPlan(id, price));
  if (productId !== 'gallipick_ad_free') plans.push(validPlan('annual', 99_000, { state: 'DRAFT' }));
  return { packageName: PACKAGE, productId, basePlans: plans, ...overrides };
}

function runtime(name, overrides = {}) {
  const env = {
    GALLIPICK_PRODUCTION_AD_FREE_ENABLED: 'true',
    GALLIPICK_PRODUCTION_BILLING_MODE: 'live',
    GALLIPICK_PRODUCTION_BILLING_TEST_UIDS: '',
    GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS: '',
    GALLIPICK_PRODUCTION_CLOUD_ENABLED: 'true',
    GALLIPICK_PRODUCTION_CLOUD_LIVE_ENABLED: 'true',
    GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED: 'true',
    GALLIPICK_PRODUCTION_CLOUD_UPLOADS_PAUSED: 'false',
    GALLIPICK_PRODUCTION_CLOUD_MAX_ORIGINAL_BYTES: '268435456',
    ...overrides,
  };
  return {
    name: `projects/${PROJECT}/locations/${REGION}/functions/${name}`,
    state: 'ACTIVE',
    serviceConfig: {
      serviceAccountEmail: 'gallipick-billing@gallipick-production.iam.gserviceaccount.com',
      environmentVariables: env,
    },
  };
}

const OWNER_TEST_EMAIL = 'GALLIPICK_PRODUCTION_BILLING_OWNER_TEST_EMAIL';
const CLOUD_ONLY_SALES = 'GALLIPICK_PRODUCTION_CLOUD_ONLY_SALES';
const OWNER = 'owner.test@example.com';

function cloudOnlyFixture() {
  const play = Object.fromEntries(Object.keys(PRODUCT_PRICE_POLICY).map(id => [id, subscription(id)]));
  play.gallipick_ad_free.basePlans = [
    validPlan('monthly', 1000, { state: 'INACTIVE' }),
    validPlan('annual', 9900, { available: false }),
    validPlan('not-yet-launched', 1000, { state: 'DRAFT' }),
  ];
  const cloud = Object.fromEntries(REQUIRED_FUNCTIONS.map(name =>
    [name, runtime(name, { [CLOUD_ONLY_SALES]: 'true', [OWNER_TEST_EMAIL]: OWNER })]));
  const envs = REQUIRED_FUNCTIONS.map(name => cloud[name].serviceConfig.environmentVariables);
  return { play, cloud, envs };
}

test('a passing fixture has Cloud monthly-only and ad-free monthly/annual in Korea', () => {
  const play = Object.fromEntries(Object.keys(PRODUCT_PRICE_POLICY).map(key =>
    [key, subscription(key)]));
  const cloud = Object.fromEntries(REQUIRED_FUNCTIONS.map(name => [name, runtime(name)]));
  const audit = evaluateCheckoutReadiness(play, cloud);
  assert.equal(audit.checkoutConfigurationReady, true);
  assert.equal(audit.playProducts.length, 4);
  assert.equal(audit.cloudFunctions.length, 2);
  assert.equal(audit.playProducts.every(p => p.ready), true);
  assert.equal(audit.cloudFunctions.every(p => p.ready), true);
  assert.equal(JSON.stringify(audit).includes('GALLIPICK_PRODUCTION_CLOUD_MAX_ORIGINAL_BYTES'), false);
});

test('Cloud-only live checkout accepts retired ad-removal plans and a private owner tester', () => {
  const { play, cloud } = cloudOnlyFixture();
  const active = play.gallipick_ad_free.basePlans[1];
  // The Play API defaults omitted availability to false and allows otherRegionsConfig to be omitted.
  delete active.regionalConfigs[0].newSubscriberAvailability;
  delete active.otherRegionsConfig;
  const audit = evaluateCheckoutReadiness(play, cloud);
  assert.equal(audit.checkoutConfigurationReady, true);
  assert.equal(audit.playProducts.every(product => product.ready), true);
  assert.equal(audit.cloudFunctions.every(fn => fn.ready), true);
  for (const privateValue of [OWNER, OWNER_TEST_EMAIL, CLOUD_ONLY_SALES]) {
    assert.equal(JSON.stringify(audit).includes(privateValue), false);
  }
});

test('either new environment field activates the Cloud-only requirements for both functions', () => {
  for (const [field, value] of [[CLOUD_ONLY_SALES, 'true'], [OWNER_TEST_EMAIL, OWNER]]) {
    const { play, cloud, envs } = cloudOnlyFixture();
    // Keep the old Play catalog valid so falling back to the legacy policy would pass.
    play.gallipick_ad_free = subscription('gallipick_ad_free');
    for (const env of envs) {
      delete env[CLOUD_ONLY_SALES];
      delete env[OWNER_TEST_EMAIL];
    }
    envs[0][field] = value;
    const audit = evaluateCheckoutReadiness(play, cloud);
    assert.equal(audit.checkoutConfigurationReady, false);
    assert.equal(audit.cloudFunctions.every(fn => !fn.ready), true);
  }
});

test('Cloud-only live checkout requires an exact true flag and one canonical owner per function', () => {
  const variants = [
    [CLOUD_ONLY_SALES, 'false'], [CLOUD_ONLY_SALES, true],
    [OWNER_TEST_EMAIL, ''], [OWNER_TEST_EMAIL, null],
    [OWNER_TEST_EMAIL, 'Owner.test@example.com'], [OWNER_TEST_EMAIL, ` ${OWNER}`],
    [OWNER_TEST_EMAIL, `${OWNER}\n`], [OWNER_TEST_EMAIL, `${OWNER},another@example.com`],
    [OWNER_TEST_EMAIL, `${'a'.repeat(65)}@example.com`],
    [OWNER_TEST_EMAIL, `owner@${'a'.repeat(255)}.com`],
  ];
  for (const [field, value] of variants) {
    const { play, cloud, envs } = cloudOnlyFixture();
    envs[1][field] = value;
    const audit = evaluateCheckoutReadiness(play, cloud);
    assert.equal(audit.checkoutConfigurationReady, false);
    assert.equal(audit.cloudFunctions[1].ready, false);
    assert.equal(evaluateCloudFunction(REQUIRED_FUNCTIONS[1], cloud[REQUIRED_FUNCTIONS[1]]).ready, false);
  }
});

test('Cloud-only live checkout rejects different owner accounts without exposing either account', () => {
  const { play, cloud, envs } = cloudOnlyFixture();
  const otherOwner = 'second.owner@example.com';
  envs[1][OWNER_TEST_EMAIL] = otherOwner;
  const audit = evaluateCheckoutReadiness(play, cloud);
  assert.equal(audit.checkoutConfigurationReady, false);
  assert.equal(audit.ownerTesterConsistency?.state, 'FAIL');
  for (const email of [OWNER, otherOwner]) {
    assert.equal(JSON.stringify(audit).includes(email), false);
  }
});

test('the owner tester never permits a legacy live billing test allowlist', () => {
  for (const [field, value] of [
    ['GALLIPICK_PRODUCTION_BILLING_TEST_UIDS', 'legacy-test-id'],
    ['GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS', 'legacy@example.com'],
    ['GALLIPICK_PRODUCTION_BILLING_TEST_EMAILS', []],
  ]) {
    const { play, cloud, envs } = cloudOnlyFixture();
    envs[1][field] = value;
    const audit = evaluateCheckoutReadiness(play, cloud);
    assert.equal(audit.checkoutConfigurationReady, false);
    assert.equal(audit.cloudFunctions[1].checks.testAllowlistEmpty.state, 'FAIL');
  }
});

test('Cloud-only live checkout rejects active ad-removal sales in any existing or future region', () => {
  for (const availability of [
    { regionalConfigs: [{ regionCode: 'US', newSubscriberAvailability: true }] },
    { otherRegionsConfig: { newSubscriberAvailability: true } },
  ]) {
    const { play, cloud } = cloudOnlyFixture();
    play.gallipick_ad_free.basePlans.push({ ...validPlan('another-plan', 1000, { available: false }),
      ...availability });
    const audit = evaluateCheckoutReadiness(play, cloud);
    assert.equal(audit.checkoutConfigurationReady, false);
    assert.equal(audit.playProducts.find(product => product.productId === 'gallipick_ad_free')
      .checks.newSalesBlocked?.state, 'FAIL');
  }
});

test('Cloud-only live checkout fails closed on unknown ad-removal plan availability', () => {
  const variants = [
    product => { delete product.basePlans; },
    product => { product.basePlans.push({ basePlanId: 'unknown', state: 'STATE_UNSPECIFIED' }); },
    product => { product.basePlans.push(null); },
    product => { product.basePlans.push({ ...product.basePlans[1], state: 'INACTIVE' }); },
    product => { delete product.basePlans[1].regionalConfigs; },
    product => { product.basePlans[1].regionalConfigs[0].newSubscriberAvailability = 'true'; },
    product => { product.basePlans[1].otherRegionsConfig = null; },
  ];
  for (const modify of variants) {
    const { play, cloud } = cloudOnlyFixture();
    modify(play.gallipick_ad_free);
    const audit = evaluateCheckoutReadiness(play, cloud);
    assert.equal(audit.checkoutConfigurationReady, false);
    assert.equal(audit.playProducts.find(product => product.productId === 'gallipick_ad_free')
      .checks.newSalesBlocked?.state, 'UNVERIFIED');
  }
});

test('Play Cloud annual ACTIVE for any new subscribers is a hard stop', () => {
  for (const product of Object.keys(PRODUCT_PRICE_POLICY).filter(x => x !== 'gallipick_ad_free')) {
    const bad = subscription(product);
    bad.basePlans.at(-1).state = 'ACTIVE';
    bad.basePlans.at(-1).regionalConfigs[0].newSubscriberAvailability = true;
    const result = evaluatePlaySubscription(product, bad);
    assert.equal(result.ready, false);
    assert.equal(result.checks.annualBlocked.detail,
      'CLOUD_ANNUAL_STILL_AVAILABLE_FOR_NEW_SUBSCRIBERS');

    bad.basePlans.at(-1).regionalConfigs[0].newSubscriberAvailability = false;
    bad.basePlans.at(-1).otherRegionsConfig.newSubscriberAvailability = true;
    assert.equal(evaluatePlaySubscription(product, bad).ready, false);
    bad.basePlans.at(-1).otherRegionsConfig.newSubscriberAvailability = false;
    assert.equal(evaluatePlaySubscription(product, bad).ready, true);
  }
});

test('Cloud base plans with an annual duration are checked regardless of their ID', () => {
  const product = subscription('gallipick_cloud_10gb');
  const yearly = { ...validPlan('annual', 99_000), basePlanId: 'yearly-v2' };
  product.basePlans.push(yearly);

  const selling = evaluatePlaySubscription(product.productId, product);
  assert.equal(selling.ready, false);
  assert.equal(selling.checks.annualBlocked.detail,
    'CLOUD_ANNUAL_STILL_AVAILABLE_FOR_NEW_SUBSCRIBERS');

  yearly.regionalConfigs[0].newSubscriberAvailability = false;
  const legacy = evaluatePlaySubscription(product.productId, product);
  assert.equal(legacy.ready, true);
  assert.equal(legacy.checks.annualBlocked.detail, 'ACTIVE_LEGACY_ANNUAL_NOT_AVAILABLE_TO_NEW_SUBSCRIBERS');

  delete yearly.autoRenewingBasePlanType;
  yearly.prepaidBasePlanType = { billingPeriodDuration: 'P1Y' };
  yearly.otherRegionsConfig.newSubscriberAvailability = true;
  assert.equal(evaluatePlaySubscription(product.productId, product).ready, false);
});

test('Korean base-plan price, currency, location, renewal period and availability are checked', () => {
  const baseline = subscription('gallipick_cloud_10gb');
  const variants = [
    plan => { plan.regionalConfigs[0].price.units = '2900'; },
    plan => { plan.regionalConfigs[0].price.currencyCode = 'USD'; },
    plan => { plan.regionalConfigs[0].newSubscriberAvailability = false; },
    plan => { plan.autoRenewingBasePlanType.billingPeriodDuration = 'P1Y'; },
    plan => { plan.state = 'DRAFT'; },
    plan => { plan.regionalConfigs = []; },
    plan => { plan.regionalConfigs[0].price.nanos = 3; },
  ];
  for (const modify of variants) {
    const product = structuredClone(baseline);
    modify(product.basePlans[0]);
    assert.equal(evaluatePlaySubscription(product.productId, product).ready, false);
  }
  assert.equal(evaluatePlaySubscription('gallipick_cloud_50gb', null).ready, false);
  assert.equal(evaluatePlaySubscription('gallipick_cloud_50gb', subscription('gallipick_ad_free')).ready, false);
});

test('ad-free annual remains on sale while Cloud annual is not', () => {
  const adFree = evaluatePlaySubscription('gallipick_ad_free', subscription('gallipick_ad_free'));
  assert.equal(adFree.ready, true);
  assert.equal(adFree.checks.annual.state, 'PASS');
  const missing = subscription('gallipick_ad_free');
  missing.basePlans = missing.basePlans.filter(plan => plan.basePlanId !== 'annual');
  assert.equal(evaluatePlaySubscription('gallipick_ad_free', missing).ready, false);
});

test('50GB and 100GB accept the approved Korean monthly price, not the former price', () => {
  for (const [productId, currentPrice, formerPrice] of [
    ['gallipick_cloud_50gb', 8900, 5900],
    ['gallipick_cloud_100gb', 15900, 10900],
  ]) {
    const product = subscription(productId, { basePlans: [validPlan('monthly', currentPrice)] });
    assert.equal(evaluatePlaySubscription(productId, product).ready, true);
    product.basePlans = [validPlan('monthly', formerPrice)];
    assert.equal(evaluatePlaySubscription(productId, product).checks.monthly.detail,
      'KRW_PRICE_DIFFERS_FROM_APPROVED_PLAN');
  }
});

test('functions must be live, approved, uploads-enabled, and have a dedicated service account', () => {
  for (const name of REQUIRED_FUNCTIONS) {
    assert.equal(evaluateCloudFunction(name, runtime(name)).ready, true);
    for (const field of [
      ['GALLIPICK_PRODUCTION_BILLING_MODE', 'license-test'],
      ['GALLIPICK_PRODUCTION_AD_FREE_ENABLED', 'false'],
      ['GALLIPICK_PRODUCTION_CLOUD_ENABLED', 'false'],
      ['GALLIPICK_PRODUCTION_CLOUD_LIVE_ENABLED', 'false'],
      ['GALLIPICK_PRODUCTION_CLOUD_RETENTION_ENABLED', 'false'],
      ['GALLIPICK_PRODUCTION_CLOUD_UPLOADS_PAUSED', 'true'],
      ['GALLIPICK_PRODUCTION_BILLING_TEST_UIDS', 'someone'],
      ['GALLIPICK_PRODUCTION_CLOUD_MAX_ORIGINAL_BYTES', '268435457'],
    ]) {
      const result = evaluateCloudFunction(name, runtime(name, { [field[0]]: field[1] }));
      assert.equal(result.ready, false, field.join('='));
    }
    assert.equal(evaluateCloudFunction(name, { ...runtime(name), state: 'FAILED' }).ready, false);
    assert.equal(evaluateCloudFunction(name, {
      ...runtime(name), serviceConfig: { ...runtime(name).serviceConfig,
        serviceAccountEmail: 'unapproved@example.iam.gserviceaccount.com' },
    }).ready, false);
    const unknown = evaluateCloudFunction(name, null);
    assert.equal(unknown.ready, false);
    assert.equal(unknown.checks.function.state, 'UNVERIFIED');
  }
});

test('missing Cloud/Play credentials cannot be interpreted as launch readiness', () => {
  const audit = evaluateCheckoutReadiness({}, {});
  assert.equal(audit.checkoutConfigurationReady, false);
  assert.equal(audit.playProducts.every(p => !p.ready), true);
  assert.equal(audit.cloudFunctions.every(p => !p.ready), true);
  assert.equal(JSON.stringify(audit).includes('access_token'), false);
});
