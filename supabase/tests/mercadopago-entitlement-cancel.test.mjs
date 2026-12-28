import assert from "node:assert/strict";
import { test } from "node:test";

const env = {
  SUPABASE_URL: "https://supabase.test.invalid",
  SUPABASE_PUBLISHABLE_KEY: "sb_publishable_local_test",
  SUPABASE_SECRET_KEY: "sb_secret_local_test",
  MERCADOPAGO_ACCESS_TOKEN: "TEST-local_test_only",
  MERCADOPAGO_ENVIRONMENT: "test",
};
const authenticatedUserId = "11111111-1111-4111-8111-111111111111";
const otherUserId = "22222222-2222-4222-8222-222222222222";
const subscriptionId = "sub-local-123";
const externalReference = `gasto-radar-pro:${authenticatedUserId}:33333333-3333-4333-8333-333333333333`;
let activeRow = null;
let failSupabase = false;
let providerCalls = 0;
const handlers = [];

globalThis.Deno = {
  env: { get: (name) => env[name] },
  serve: (handler) => handlers.push(handler),
};

await import("../functions/mp-get-entitlement/index.ts");
await import("../functions/mp-cancel-subscription/index.ts");
const [getEntitlement, cancelSubscription] = handlers;

function baseRow(overrides = {}) {
  return {
    user_id: authenticatedUserId,
    plan: "pro",
    status: "active",
    provider: "mercadopago",
    provider_subscription_id: subscriptionId,
    provider_external_reference: externalReference,
    current_period_end: new Date(Date.now() + 20 * 24 * 60 * 60 * 1000).toISOString(),
    last_payment_status: "approved",
    ...overrides,
  };
}

function currentSubscription(status = "authorized") {
  return {
    id: subscriptionId,
    collector_id: "123456789",
    external_reference: externalReference,
    status,
    auto_recurring: {
      transaction_amount: 9,
      currency_id: "BRL",
      frequency: 1,
      frequency_type: "months",
    },
  };
}

function installFetch({ userId = authenticatedUserId, providerFailure = false } = {}) {
  providerCalls = 0;
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(String(input));
    if (url.hostname === "supabase.test.invalid" && url.pathname === "/auth/v1/user") {
      return Response.json({ id: userId, email: "person@example.invalid" });
    }
    if (url.hostname === "supabase.test.invalid" && url.pathname.startsWith("/rest/v1/")) {
      if (failSupabase) return Response.json({ message: "temporary database outage" }, { status: 503 });
      if (url.pathname.endsWith("/gasto_radar_entitlements")) {
        const requestedUserId = url.searchParams.get("user_id")?.replace(/^eq\./, "");
        if (init.method === "PATCH") {
          if (!activeRow || requestedUserId !== activeRow.user_id) return Response.json([]);
          activeRow = { ...activeRow, ...JSON.parse(init.body) };
          return Response.json([structuredClone(activeRow)]);
        }
        return Response.json(activeRow && requestedUserId === activeRow.user_id
          ? [structuredClone(activeRow)] : []);
      }
      if (url.pathname.endsWith("/rpc/gasto_radar_apply_mp_event")) {
        const event = JSON.parse(init.body);
        assert.equal(event.p_user_id, authenticatedUserId);
        assert.equal(event.p_external_reference, externalReference);
        assert.equal(event.p_subscription_id, subscriptionId);
        assert.equal(event.p_payment_status, "approved");
        assert.equal(event.p_payment_id, "payment-approved-1");
        activeRow = {
          ...activeRow,
          provider_subscription_id: event.p_subscription_id,
          plan: "pro",
          status: "active",
          current_period_start: event.p_period_start,
          current_period_end: event.p_period_end,
          last_payment_id: event.p_payment_id,
          last_payment_at: event.p_payment_at,
          last_payment_status: "approved",
        };
        return Response.json(true);
      }
      return Response.json({ message: "unexpected Supabase path" }, { status: 404 });
    }
    if (url.hostname === "api.mercadopago.com") {
      providerCalls++;
      if (providerFailure) return Response.json({ message: "temporary provider outage" }, { status: 503 });
      if (url.pathname === "/users/me") return Response.json({ id: "123456789" });
      if (url.pathname === "/preapproval/search") return Response.json({ results: [{
        ...currentSubscription(),
        next_payment_date: new Date(Date.now() + 30 * 24 * 60 * 60 * 1000).toISOString(),
      }] });
      if (url.pathname === "/authorized_payments/search") return Response.json({ results: [{
        preapproval_id: subscriptionId,
        date_approved: new Date().toISOString(),
        payment: { id: "payment-approved-1", status: "approved" },
      }] });
      if (url.pathname === "/v1/payments/payment-approved-1") return Response.json({
        id: "payment-approved-1",
        status: "approved",
        transaction_amount: 9,
        currency_id: "BRL",
        collector_id: "123456789",
        date_approved: new Date().toISOString(),
      });
      if (url.pathname === `/preapproval/${subscriptionId}`) {
        if (init.method === "PUT") return Response.json(currentSubscription("cancelled"));
        return Response.json(currentSubscription());
      }
      return Response.json({ message: "unexpected Mercado Pago path" }, { status: 404 });
    }
    throw new Error(`Unexpected host ${url.hostname}`);
  };
}

function request(handler) {
  return handler(new Request("https://supabase.test.invalid/functions/v1/test", {
    method: "POST",
    headers: { authorization: "Bearer local-user-session" },
  }));
}

test("entitlement without a row returns Free", async () => {
  failSupabase = false;
  activeRow = null;
  installFetch();
  const response = await request(getEntitlement);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.plan, "free");
  assert.equal(body.has_access, false);
});

test("expired paid entitlement returns Free", async () => {
  failSupabase = false;
  activeRow = baseRow({ current_period_end: "2020-01-01T00:00:00.000Z" });
  installFetch();
  const response = await request(getEntitlement);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.plan, "free");
  assert.equal(body.has_access, false);
  assert.equal(body.status, "expired");
});

test("entitlement lookup links an unlinked confirmed subscription and returns Pro", async () => {
  failSupabase = false;
  activeRow = baseRow({
    plan: "free",
    status: "pending",
    provider_subscription_id: null,
    current_period_end: null,
    last_payment_status: null,
  });
  installFetch();
  const response = await request(getEntitlement);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.plan, "pro");
  assert.equal(body.has_access, true);
  assert.equal(activeRow.provider_subscription_id, subscriptionId);
  assert.equal(activeRow.last_payment_status, "approved");
});

test("entitlement lookup reports Supabase failures instead of granting Pro", async () => {
  failSupabase = true;
  activeRow = baseRow();
  installFetch();
  const response = await request(getEntitlement);
  assert.equal(response.status, 502);
  failSupabase = false;
});

test("cancel is scoped to the authenticated user's entitlement", async () => {
  failSupabase = false;
  activeRow = baseRow();
  installFetch({ userId: otherUserId });
  const response = await request(cancelSubscription);
  assert.equal(response.status, 404);
  assert.equal(providerCalls, 0);
});

test("cancel preserves the already-paid period", async () => {
  failSupabase = false;
  const paidUntil = new Date(Date.now() + 20 * 24 * 60 * 60 * 1000).toISOString();
  activeRow = baseRow({ current_period_end: paidUntil });
  installFetch();
  const response = await request(cancelSubscription);
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.status, "canceled");
  assert.equal(body.access_until, paidUntil);
  assert.equal(activeRow.status, "canceled");
  assert.equal(activeRow.plan, "pro");
});

test("cancel reports Mercado Pago and Supabase failures", async () => {
  failSupabase = false;
  activeRow = baseRow();
  installFetch({ providerFailure: true });
  let response = await request(cancelSubscription);
  assert.equal(response.status, 502);

  activeRow = baseRow();
  failSupabase = true;
  installFetch();
  response = await request(cancelSubscription);
  assert.equal(response.status, 502);
  failSupabase = false;
});
