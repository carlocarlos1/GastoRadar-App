import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";

const environment = {
  SUPABASE_URL: "https://supabase.test.invalid",
  SUPABASE_SECRET_KEY: "sb_secret_local_test_only",
  MERCADOPAGO_ACCESS_TOKEN: "TEST-local_test_only",
  MERCADOPAGO_WEBHOOK_SECRET: "local_webhook_secret_only",
  MERCADOPAGO_ENVIRONMENT: "test",
};
let webhook;
globalThis.Deno = {
  env: { get: (name) => environment[name] },
  serve: (handler) => { webhook = handler; },
};
await import("../functions/mp-webhook/index.ts");

const userId = "11111111-1111-4111-8111-111111111111";
const otherUserId = "22222222-2222-4222-8222-222222222222";
const reference = `gasto-radar-pro:${userId}:33333333-3333-4333-8333-333333333333`;
const subscriptionId = "sub-local-123";
const sellerId = "123456789";
const futureStart = "2026-12-14T00:00:00.000Z";
const futureEnd = "2027-01-14T00:00:00.000Z";

function basePayment(id = "9001", overrides = {}) {
  return {
    id,
    status: "approved",
    status_detail: "accredited",
    transaction_amount: 9,
    transaction_amount_refunded: 0,
    currency_id: "BRL",
    collector_id: sellerId,
    live_mode: false,
    preapproval_id: subscriptionId,
    external_reference: reference,
    date_approved: futureStart,
    date_created: futureStart,
    ...overrides,
  };
}

function baseSubscription(overrides = {}) {
  return {
    id: subscriptionId,
    collector_id: sellerId,
    external_reference: reference,
    status: "authorized",
    next_payment_date: futureEnd,
    auto_recurring: {
      transaction_amount: 9,
      currency_id: "BRL",
      frequency: 1,
      frequency_type: "months",
    },
    ...overrides,
  };
}

function baseRow(overrides = {}) {
  return {
    user_id: userId,
    plan: "free",
    status: "pending",
    provider: "mercadopago",
    provider_subscription_id: subscriptionId,
    provider_external_reference: reference,
    current_period_start: null,
    current_period_end: null,
    last_payment_id: null,
    last_payment_at: null,
    last_payment_status: null,
    ...overrides,
  };
}

function makeState(overrides = {}) {
  const state = {
    row: baseRow(),
    subscription: baseSubscription(),
    payments: new Map([["9001", basePayment()]]),
    chargebacks: new Map(),
    claims: new Map(),
    seenEvents: new Map(),
    rpcCalls: [],
    rpcTail: Promise.resolve(),
    failProvider: false,
    ...overrides,
  };
  return state;
}

function rpcSimulation(state, args) {
  state.rpcCalls.push(structuredClone(args));
  assert.equal(Object.keys(args).length, 12);
  assert.equal(args.p_user_id, state.row.user_id);
  assert.equal(args.p_subscription_id, state.row.provider_subscription_id);
  assert.equal(args.p_external_reference, state.row.provider_external_reference);
  assert.ok(args.p_status);

  const priorEvent = state.seenEvents.get(args.p_event_id);
  if (priorEvent) {
    assert.deepEqual(priorEvent, [args.p_event_type, args.p_resource_id]);
    return false;
  }
  state.seenEvents.set(args.p_event_id, [args.p_event_type, args.p_resource_id]);

  const row = state.row;
  const keepCanceled = row.status === "canceled";
  const paymentStatus = args.p_payment_status;
  if (paymentStatus === "in_mediation") return true;

  if (["refunded", "charged_back"].includes(paymentStatus)) {
    if (args.p_payment_id !== row.last_payment_id) return false;
    row.plan = "free";
    row.status = keepCanceled ? "canceled" : args.p_status;
    row.last_payment_status = paymentStatus;
    return true;
  }

  if (paymentStatus) {
    if (args.p_payment_id === row.last_payment_id) {
      if (paymentStatus === "approved"
        && ["in_mediation", "charged_back"].includes(row.last_payment_status)
        && Date.parse(row.current_period_end) > Date.now()) {
        row.plan = "pro";
        row.status = keepCanceled ? "canceled" : args.p_status;
        row.last_payment_status = "approved";
        return true;
      }
      return false;
    }
    if (row.last_payment_at && Date.parse(args.p_payment_at) <= Date.parse(row.last_payment_at)) return false;
  }

  if (paymentStatus === "approved") {
    row.current_period_start = args.p_period_start;
    row.current_period_end = Date.parse(row.current_period_end ?? "") > Date.parse(args.p_period_end)
      ? row.current_period_end : args.p_period_end;
    row.last_payment_id = args.p_payment_id;
    row.last_payment_at = args.p_payment_at;
    row.last_payment_status = "approved";
  }
  row.status = keepCanceled ? "canceled" : args.p_status;
  row.plan = Date.parse(row.current_period_end ?? "") > Date.now() ? "pro" : "free";
  return true;
}

function installFetch(state) {
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(String(input));
    if (state.failProvider && url.hostname === "api.mercadopago.com") {
      return new Response("temporary failure", { status: 503 });
    }
    if (url.hostname === "api.mercadopago.com") {
      if (url.pathname === "/users/me") return Response.json({ id: sellerId });
      if (url.pathname.startsWith("/preapproval/")) return Response.json(state.subscription);
      if (url.pathname.startsWith("/authorized_payments/")) {
        return Response.json({ id: url.pathname.split("/").at(-1), preapproval_id: subscriptionId, payment_id: "9001" });
      }
      if (url.pathname.startsWith("/v1/payments/")) {
        return Response.json(state.payments.get(url.pathname.split("/").at(-1)) ?? { message: "missing" }, {
          status: state.payments.has(url.pathname.split("/").at(-1)) ? 200 : 404,
        });
      }
      if (url.pathname.startsWith("/v1/chargebacks/search")) {
        const paymentId = url.searchParams.get("payment_id");
        const results = [...state.chargebacks.values()]
          .filter((item) => item.payments.includes(paymentId))
          .map((item) => ({ id: item.id, payments: [{}] }));
        return Response.json({ paging: { total: results.length }, results });
      }
      if (url.pathname.startsWith("/v1/chargebacks/")) {
        const item = state.chargebacks.get(url.pathname.split("/").at(-1));
        return item ? Response.json(item) : Response.json({ message: "missing" }, { status: 404 });
      }
      if (url.pathname.startsWith("/post-purchase/v1/claims/")) {
        const item = state.claims.get(url.pathname.split("/").at(-1));
        return item ? Response.json(item) : Response.json({ message: "missing" }, { status: 404 });
      }
      return Response.json({ message: `unexpected provider path ${url.pathname}` }, { status: 404 });
    }

    if (url.hostname === "supabase.test.invalid") {
      if (url.pathname.endsWith("/gasto_radar_entitlements")) {
        const requestedUserId = url.searchParams.get("user_id")?.replace(/^eq\./, "");
        const requestedSubscriptionId = url.searchParams.get("provider_subscription_id")?.replace(/^eq\./, "");
        const requestedReference = url.searchParams.get("provider_external_reference")?.replace(/^eq\./, "");
        return Response.json(requestedUserId && requestedUserId !== state.row.user_id
          ? []
          : requestedSubscriptionId && requestedSubscriptionId !== state.row.provider_subscription_id
            ? []
            : requestedReference && requestedReference !== state.row.provider_external_reference
              ? [] : [structuredClone(state.row)]);
      }
      if (url.pathname.endsWith("/rpc/gasto_radar_apply_mp_event")) {
        const args = JSON.parse(init.body);
        const run = state.rpcTail.then(() => rpcSimulation(state, args));
        state.rpcTail = run.catch(() => {});
        const result = await run;
        return Response.json(result);
      }
      return Response.json({ message: `unexpected Supabase path ${url.pathname}` }, { status: 404 });
    }
    throw new Error(`unexpected host ${url.hostname}`);
  };
}

async function signedRequest({ state, dataId = "9001", type = "payment", id = "90000000000000000001", body = {}, signed = true, liveMode }) {
  installFetch(state);
  const eventLiveMode = liveMode ?? environment.MERCADOPAGO_ENVIRONMENT === "production";
  const payload = { id, type, live_mode: eventLiveMode, data: { id: dataId, ...body } };
  // Keep the notification ID as a raw JSON integer to exercise lossless parsing.
  const raw = `{"id":${id},"type":${JSON.stringify(type)},"live_mode":${eventLiveMode},"data":${JSON.stringify(payload.data)}}`;
  const ts = "1765756800";
  const requestId = "local-test-request-id";
  const manifest = `id:${dataId};request-id:${requestId};ts:${ts};`;
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(environment.MERCADOPAGO_WEBHOOK_SECRET), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const digest = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(manifest)));
  const v1 = [...digest].map((byte) => byte.toString(16).padStart(2, "0")).join("");
  const signature = signed ? `ts=${ts},v1=${v1}` : `ts=${ts},v1=${"0".repeat(64)}`;
  const request = new Request(`https://edge.test.invalid/mp-webhook?data.id=${encodeURIComponent(dataId)}&type=${encodeURIComponent(type)}`, {
    method: "POST",
    headers: { "x-request-id": requestId, "x-signature": signature, "content-type": "application/json" },
    body: raw,
  });
  const response = await webhook(request);
  return { response, body: await response.json(), payload };
}

function production() {
  environment.MERCADOPAGO_ENVIRONMENT = "production";
  environment.MERCADOPAGO_ACCESS_TOKEN = "APP_USR-local_test_only";
}

function testing() {
  environment.MERCADOPAGO_ENVIRONMENT = "test";
  environment.MERCADOPAGO_ACCESS_TOKEN = "TEST-local_test_only";
}

test("RPC SQL contract stays boolean, 12 args, row-locked and service-only", async () => {
  const sql = await readFile(new URL("../migrations/20261206000100_mercadopago_subscriptions.sql", import.meta.url), "utf8");
  const rpc = sql.slice(sql.indexOf("create or replace function public.gasto_radar_apply_mp_event("), sql.indexOf("-- Atomically reserve", sql.indexOf("create or replace function public.gasto_radar_apply_mp_event(")));
  assert.match(rpc, /returns boolean/i);
  assert.match(rpc, /for update/i);
  assert.match(rpc, /on conflict \(event_id\) do nothing/i);
  assert.match(rpc, /p_status is null/i);
  assert.match(rpc, /revoke all on function public\.gasto_radar_apply_mp_event[\s\S]*from public, anon, authenticated/i);
  assert.match(rpc, /grant execute on function public\.gasto_radar_apply_mp_event[\s\S]*to service_role/i);
  const names = [...rpc.matchAll(/\b(p_event_id|p_event_type|p_resource_id|p_user_id|p_subscription_id|p_external_reference|p_status|p_payment_status|p_payment_id|p_payment_at|p_period_start|p_period_end)\s+(?:text|uuid|timestamptz)/gi)];
  assert.equal(names.length, 12);
  const linkSql = await readFile(new URL("../manual/003_mp_link_subscription_by_external_reference.sql", import.meta.url), "utf8");
  assert.equal((linkSql.match(/e\.provider_subscription_id = p_subscription_id or e\.provider_subscription_id is null/gi) ?? []).length, 2);
  assert.match(linkSql, /grant execute on function public\.gasto_radar_apply_mp_event[\s\S]*to service_role/i);
  const config = await readFile(new URL("../config.toml", import.meta.url), "utf8");
  for (const name of ["mp-create-subscription", "mp-cancel-subscription", "mp-get-entitlement"]) {
    assert.match(config, new RegExp(`\\[functions\\.${name}\\]\\s+verify_jwt = true`));
  }
  for (const name of ["mp-webhook", "mp-return"]) {
    assert.match(config, new RegExp(`\\[functions\\.${name}\\]\\s+verify_jwt = false`));
  }
});

test("approved R$9 BRL payment grants Pro and passes all 12 exact RPC parameters", async () => {
  testing();
  const state = makeState();
  const { response, body } = await signedRequest({ state });
  assert.equal(response.status, 200);
  assert.equal(body.applied, true);
  assert.equal(state.row.plan, "pro");
  assert.equal(state.rpcCalls[0].p_event_id, "90000000000000000001");
  assert.equal(state.rpcCalls[0].p_payment_status, "approved");
  assert.equal(Object.keys(state.rpcCalls[0]).length, 12);
});

test("test APP_USR token is accepted only with a test-mode webhook event", async () => {
  testing();
  environment.MERCADOPAGO_ACCESS_TOKEN = "APP_USR-local_test_only";
  const state = makeState();
  const result = await signedRequest({ state, liveMode: false });
  assert.equal(result.response.status, 200);
  assert.equal(result.body.applied, true);
  assert.equal(state.row.plan, "pro");

  const mismatchState = makeState();
  const mismatch = await signedRequest({ state: mismatchState, liveMode: true, id: "90000000000000000103" });
  assert.equal(mismatch.response.status, 403);
  assert.equal(mismatchState.rpcCalls.length, 0);
  testing();
});

test("pending, rejected and subscription-authorized-without-payment never grant Pro", async () => {
  testing();
  for (const status of ["pending", "rejected", "in_process", "authorized"]) {
    const state = makeState({ payments: new Map([["9001", basePayment("9001", { status })]]) });
    const result = await signedRequest({ state, id: `${90000000000000000010n + BigInt(status.length)}`, body: {}, });
    assert.equal(result.response.status, 200);
    assert.equal(state.row.plan, "free", status);
  }
  const state = makeState();
  const result = await signedRequest({ state, type: "subscription_preapproval", dataId: subscriptionId, id: "90000000000000000025" });
  assert.equal(result.response.status, 200);
  assert.equal(state.row.plan, "free");
});

test("wrong amount, currency, payment reference and free-trial subscription fail closed", async () => {
  testing();
  for (const override of [{ transaction_amount: 10 }, { currency_id: "USD" }, { external_reference: "other-user" }]) {
    const state = makeState({ payments: new Map([["9001", basePayment("9001", override)]]) });
    const result = await signedRequest({ state, id: `${90000000000000000030n + BigInt(Object.keys(override)[0].length)}` });
    assert.equal(result.response.status, 422);
    assert.equal(state.row.plan, "free");
    assert.equal(state.rpcCalls.length, 0);
  }
  const state = makeState({ subscription: baseSubscription({ auto_recurring: { ...baseSubscription().auto_recurring, free_trial: { frequency: 1, frequency_type: "months" } } }) });
  const result = await signedRequest({ state });
  assert.equal(result.response.status, 422);
  assert.equal(state.row.plan, "free");

  const noTrial = makeState({ subscription: baseSubscription({ auto_recurring: { ...baseSubscription().auto_recurring, free_trial: null } }) });
  const noTrialResult = await signedRequest({ state: noTrial });
  assert.equal(noTrialResult.response.status, 200);
  assert.equal(noTrial.row.plan, "pro");
});

test("duplicate webhook and duplicate payment do not extend the paid period", async () => {
  testing();
  const state = makeState();
  const first = await signedRequest({ state, id: "90000000000000000040" });
  const originalEnd = state.row.current_period_end;
  const duplicateEvent = await signedRequest({ state, id: "90000000000000000040" });
  assert.equal(first.body.applied, true);
  assert.equal(duplicateEvent.body.applied, false);
  const secondEventSamePayment = await signedRequest({ state, id: "90000000000000000041" });
  assert.equal(secondEventSamePayment.body.applied, false);
  assert.equal(state.row.current_period_end, originalEnd);
});

test("late older payment cannot overwrite the most recent approved charge", async () => {
  testing();
  const row = baseRow({
    plan: "pro", status: "active", current_period_start: "2026-12-14T00:00:00.000Z",
    current_period_end: futureEnd, last_payment_id: "9002", last_payment_at: "2026-12-14T00:00:00.000Z", last_payment_status: "approved",
  });
  const older = basePayment("9001", { date_approved: "2026-12-01T00:00:00.000Z", date_created: "2026-12-01T00:00:00.000Z" });
  const state = makeState({ row, payments: new Map([["9001", older]]) });
  const result = await signedRequest({ state, id: "90000000000000000050" });
  assert.equal(result.body.applied, false);
  assert.equal(state.row.last_payment_id, "9002");
  assert.equal(state.row.plan, "pro");
  assert.equal(state.row.current_period_end, futureEnd);
});

test("cancellation keeps a valid paid period, but does not create access without a payment", async () => {
  testing();
  const paid = makeState({ subscription: baseSubscription({ status: "cancelled" }), row: baseRow({ plan: "pro", status: "active", current_period_end: futureEnd, last_payment_id: "9001", last_payment_at: futureStart, last_payment_status: "approved" }) });
  const paidResult = await signedRequest({ state: paid, type: "subscription_preapproval", dataId: subscriptionId, id: "90000000000000000060" });
  assert.equal(paidResult.response.status, 200);
  assert.equal(paid.row.plan, "pro");
  assert.equal(paid.row.status, "canceled");

  const unpaid = makeState({ subscription: baseSubscription({ status: "cancelled" }) });
  await signedRequest({ state: unpaid, type: "subscription_preapproval", dataId: subscriptionId, id: "90000000000000000061" });
  assert.equal(unpaid.row.plan, "free");
});

test("open mediation preserves Pro; seller-favorable resolution restores only existing period", async () => {
  production();
  const row = baseRow({ plan: "pro", status: "active", current_period_start: futureStart, current_period_end: futureEnd, last_payment_id: "9001", last_payment_at: futureStart, last_payment_status: "approved" });
  const payment = basePayment("9001", { status: "in_mediation", live_mode: true });
  const openCase = { id: "case-1", payments: [9001], currency: "BRL", amount: "9.00", coverage_applied: null, live_mode: true };
  const open = makeState({ row: structuredClone(row), payments: new Map([["9001", payment]]), chargebacks: new Map([["case-1", openCase]]) });
  await signedRequest({ state: open, type: "topic_chargebacks_wh", dataId: "case-1", body: { payment_id: "9001" }, id: "90000000000000000070" });
  assert.equal(open.row.plan, "pro");
  assert.equal(open.row.last_payment_status, "approved");

  const restoredRow = baseRow({ ...row, plan: "free", status: "past_due", last_payment_status: "charged_back" });
  const favorable = makeState({ row: restoredRow, payments: new Map([["9001", basePayment("9001", { status: "charged_back", live_mode: true })]]), chargebacks: new Map([["case-2", { ...openCase, id: "case-2", coverage_applied: true }]]) });
  const beforeEnd = favorable.row.current_period_end;
  await signedRequest({ state: favorable, type: "topic_chargebacks_wh", dataId: "case-2", body: { payment_id: "9001" }, id: "90000000000000000071" });
  assert.equal(favorable.row.plan, "pro");
  assert.equal(favorable.row.current_period_end, beforeEnd);
});

test("closed mediation claim without an API-confirmed chargeback remains retryable", async () => {
  production();
  const claim = { id: "claim-1", resource: "payment", resource_id: "9001", status: "closed", type: "mediations" };
  const state = makeState({
    claims: new Map([["claim-1", claim]]),
    payments: new Map([["9001", basePayment("9001", { status: "approved", live_mode: true })]]),
  });
  const result = await signedRequest({ state, type: "topic_claims_integration_wh", dataId: "claim-1", id: "90000000000000000072" });
  assert.equal(result.response.status, 503);
  assert.equal(state.rpcCalls.length, 0);
  assert.equal(state.row.plan, "free");
});

test("seller-unfavorable chargeback and full refund revoke only the matching latest payment", async () => {
  production();
  const row = baseRow({ plan: "pro", status: "active", current_period_end: futureEnd, last_payment_id: "9001", last_payment_at: futureStart, last_payment_status: "approved" });
  const payment = basePayment("9001", { status: "charged_back", live_mode: true });
  const adverse = makeState({ row: structuredClone(row), payments: new Map([["9001", payment]]), chargebacks: new Map([["case-3", { id: "case-3", payments: [9001], currency: "BRL", amount: 9, coverage_applied: false, live_mode: true }]]) });
  await signedRequest({ state: adverse, type: "topic_chargebacks_wh", dataId: "case-3", body: { payment_id: "9001" }, id: "90000000000000000080" });
  assert.equal(adverse.row.plan, "free");
  assert.equal(adverse.row.last_payment_status, "charged_back");

  testing();
  const refunded = makeState({ row: structuredClone(row), payments: new Map([["9001", basePayment("9001", { status: "refunded", status_detail: "refunded", transaction_amount_refunded: 9 })]]) });
  await signedRequest({ state: refunded, id: "90000000000000000081" });
  assert.equal(refunded.row.plan, "free");
});

test("partial refund and dispute on an older charge cannot revoke a newer renewal", async () => {
  testing();
  const latest = baseRow({ plan: "pro", status: "active", current_period_end: futureEnd, last_payment_id: "9002", last_payment_at: "2026-12-14T00:00:00.000Z", last_payment_status: "approved" });
  const partial = makeState({ row: structuredClone(latest), payments: new Map([["9001", basePayment("9001", { status: "approved", status_detail: "partially_refunded", transaction_amount_refunded: 2 })]]) });
  const partialResult = await signedRequest({ state: partial });
  assert.equal(partial.row.plan, "pro");
  assert.equal(partialResult.body.applied, false);

  production();
  const oldChargebackPayment = basePayment("9001", { status: "charged_back", live_mode: true, date_approved: "2026-12-01T00:00:00.000Z" });
  const olderCase = { id: "case-old", payments: [9001], currency: "BRL", amount: 9, coverage_applied: false, live_mode: true };
  const oldDispute = makeState({ row: structuredClone(latest), payments: new Map([["9001", oldChargebackPayment]]), chargebacks: new Map([["case-old", olderCase]]) });
  await signedRequest({ state: oldDispute, type: "topic_chargebacks_wh", dataId: "case-old", body: { payment_id: "9001" }, id: "90000000000000000091" });
  assert.equal(oldDispute.row.plan, "pro");
  assert.equal(oldDispute.row.last_payment_id, "9002");
});

test("cross-user reference, invalid HMAC, environment mismatch and API outage fail closed", async () => {
  testing();
  const state = makeState({ subscription: baseSubscription({ external_reference: `gasto-radar-pro:${otherUserId}:44444444-4444-4444-8444-444444444444` }) });
  const crossUser = await signedRequest({ state });
  assert.equal(crossUser.body.ignored, true);
  assert.equal(state.rpcCalls.length, 0);

  const invalid = await signedRequest({ state: makeState(), signed: false });
  assert.equal(invalid.response.status, 401);

  production();
  const mismatch = await signedRequest({ state: makeState(), liveMode: false });
  assert.equal(mismatch.response.status, 403);

  testing();
  const outageState = makeState({ failProvider: true });
  const outage = await signedRequest({ state: outageState });
  assert.equal(outage.response.status, 503);
  assert.equal(outageState.rpcCalls.length, 0);
});

test("simultaneous deliveries for one payment extend the period once", async () => {
  testing();
  const state = makeState();
  const [a, b] = await Promise.all([
    signedRequest({ state, id: "90000000000000000101" }),
    signedRequest({ state, id: "90000000000000000102" }),
  ]);
  assert.equal([a.body.applied, b.body.applied].filter(Boolean).length, 1);
  assert.equal(state.row.plan, "pro");
  assert.equal(state.row.current_period_end, futureEnd);
});
