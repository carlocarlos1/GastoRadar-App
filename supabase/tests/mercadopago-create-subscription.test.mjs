import assert from "node:assert/strict";
import { test } from "node:test";

const env = {
  SUPABASE_URL: "https://supabase.test.invalid",
  SUPABASE_PUBLISHABLE_KEY: "sb_publishable_local_test",
  SUPABASE_SECRET_KEY: "sb_secret_local_test",
  MERCADOPAGO_ACCESS_TOKEN: "APP_USR-local_test_only",
  MERCADOPAGO_ENVIRONMENT: "test",
};
let handler;
globalThis.Deno = {
  env: { get: (name) => env[name] },
  serve: (value) => { handler = value; },
};
await import("../functions/mp-create-subscription/index.ts");

test("test APP_USR token can create pending R$9 BRL monthly checkout without granting Pro", async () => {
  let createdBody;
  let reservedReference;
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(String(input));
    if (url.hostname === "supabase.test.invalid" && url.pathname === "/auth/v1/user") {
      return Response.json({ id: "11111111-1111-4111-8111-111111111111", email: "person@example.invalid" });
    }
    if (url.hostname === "api.mercadopago.com" && url.pathname === "/users/me") {
      return Response.json({ id: "123456789" });
    }
    if (url.hostname === "supabase.test.invalid" && url.pathname.endsWith("/gasto_radar_entitlements")) {
      if (init.method === "PATCH") return new Response(null, { status: 204 });
      return Response.json([]);
    }
    if (url.hostname === "supabase.test.invalid" && url.pathname.endsWith("/rpc/gasto_radar_reserve_mp_subscription")) {
      reservedReference = JSON.parse(init.body).p_external_reference;
      return Response.json({
        external_reference: reservedReference,
        provider_subscription_id: null,
        authorization_url: null,
        status: "pending",
        plan: "free",
        current_period_end: null,
      });
    }
    if (url.hostname === "api.mercadopago.com" && url.pathname === "/preapproval" && init.method === "POST") {
      createdBody = JSON.parse(init.body);
      return Response.json({
        id: "sub-local-123",
        status: "pending",
        init_point: "https://www.mercadopago.com.br/subscriptions/checkout?preapproval_id=sub-local-123",
        sandbox_init_point: "https://sandbox.mercadopago.com.br/subscriptions/checkout?preapproval_id=sub-local-123",
        external_reference: createdBody.external_reference,
        collector_id: "123456789",
        auto_recurring: createdBody.auto_recurring,
      });
    }
    throw new Error(`Unexpected request: ${init.method ?? "GET"} ${url.hostname}${url.pathname}`);
  };

  const response = await handler(new Request("https://supabase.test.invalid/functions/v1/mp-create-subscription", {
    method: "POST",
    headers: { authorization: "Bearer local-user-session" },
  }));
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.equal(body.status, "pending");
  assert.ok(body.authorization_url.startsWith("https://sandbox.mercadopago.com.br/"));
  assert.equal(createdBody.status, "pending");
  assert.deepEqual(createdBody.auto_recurring, {
    frequency: 1,
    frequency_type: "months",
    transaction_amount: 9,
    currency_id: "BRL",
  });
  assert.equal(createdBody.external_reference, reservedReference);
  assert.equal(Object.hasOwn(body, "plan"), false);
});

test("legacy TEST token is rejected when the configured environment is production", async () => {
  const previousEnvironment = env.MERCADOPAGO_ENVIRONMENT;
  const previousToken = env.MERCADOPAGO_ACCESS_TOKEN;
  env.MERCADOPAGO_ENVIRONMENT = "production";
  env.MERCADOPAGO_ACCESS_TOKEN = "TEST-local_test_only";
  let providerCalled = false;
  globalThis.fetch = async (input) => {
    const url = new URL(String(input));
    if (url.pathname === "/auth/v1/user") {
      return Response.json({ id: "11111111-1111-4111-8111-111111111111", email: "person@example.invalid" });
    }
    if (url.hostname === "api.mercadopago.com") providerCalled = true;
    throw new Error(`Unexpected request: ${url.hostname}${url.pathname}`);
  };

  try {
    const response = await handler(new Request("https://supabase.test.invalid/functions/v1/mp-create-subscription", {
      method: "POST",
      headers: { authorization: "Bearer local-user-session" },
    }));
    assert.equal(response.status, 502);
    assert.equal(providerCalled, false);
  } finally {
    env.MERCADOPAGO_ENVIRONMENT = previousEnvironment;
    env.MERCADOPAGO_ACCESS_TOKEN = previousToken;
  }
});

test("APP_USR token is rejected when the configured Mercado Pago environment is invalid", async () => {
  const previousEnvironment = env.MERCADOPAGO_ENVIRONMENT;
  env.MERCADOPAGO_ENVIRONMENT = "sandbox";
  let providerCalled = false;
  globalThis.fetch = async (input) => {
    const url = new URL(String(input));
    if (url.pathname === "/auth/v1/user") {
      return Response.json({ id: "11111111-1111-4111-8111-111111111111", email: "person@example.invalid" });
    }
    if (url.hostname === "api.mercadopago.com") providerCalled = true;
    throw new Error(`Unexpected request: ${url.hostname}${url.pathname}`);
  };

  try {
    const response = await handler(new Request("https://supabase.test.invalid/functions/v1/mp-create-subscription", {
      method: "POST",
      headers: { authorization: "Bearer local-user-session" },
    }));
    assert.equal(response.status, 502);
    assert.equal(providerCalled, false);
  } finally {
    env.MERCADOPAGO_ENVIRONMENT = previousEnvironment;
  }
});

test("subscription creation rejects an unauthenticated user before calling Mercado Pago", async () => {
  let providerCalled = false;
  globalThis.fetch = async (input) => {
    const url = new URL(String(input));
    if (url.pathname === "/auth/v1/user") return Response.json({ message: "invalid token" }, { status: 401 });
    if (url.hostname === "api.mercadopago.com") providerCalled = true;
    throw new Error(`Unexpected request: ${url.hostname}${url.pathname}`);
  };

  const response = await handler(new Request("https://supabase.test.invalid/functions/v1/mp-create-subscription", {
    method: "POST",
  }));
  assert.equal(response.status, 401);
  assert.equal(providerCalled, false);
});

test("subscription creation fails closed on provider or Supabase transport errors", async () => {
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(String(input));
    if (url.pathname === "/auth/v1/user") {
      return Response.json({ id: "11111111-1111-4111-8111-111111111111", email: "person@example.invalid" });
    }
    if (url.hostname === "api.mercadopago.com" && url.pathname === "/users/me") {
      return Response.json({ message: "temporary outage" }, { status: 503 });
    }
    throw new Error(`Unexpected request: ${init.method ?? "GET"} ${url.hostname}${url.pathname}`);
  };
  let response = await handler(new Request("https://supabase.test.invalid/functions/v1/mp-create-subscription", {
    method: "POST",
    headers: { authorization: "Bearer local-user-session" },
  }));
  assert.equal(response.status, 502);

  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(String(input));
    if (url.pathname === "/auth/v1/user") {
      return Response.json({ id: "11111111-1111-4111-8111-111111111111", email: "person@example.invalid" });
    }
    if (url.hostname === "api.mercadopago.com" && url.pathname === "/users/me") {
      return Response.json({ id: "123456789" });
    }
    if (url.hostname === "supabase.test.invalid" && url.pathname.endsWith("/gasto_radar_entitlements")) {
      return Response.json({ message: "temporary database outage" }, { status: 503 });
    }
    throw new Error(`Unexpected request: ${init.method ?? "GET"} ${url.hostname}${url.pathname}`);
  };
  response = await handler(new Request("https://supabase.test.invalid/functions/v1/mp-create-subscription", {
    method: "POST",
    headers: { authorization: "Bearer local-user-session" },
  }));
  assert.equal(response.status, 502);
});

