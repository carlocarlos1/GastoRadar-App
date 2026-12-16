export const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;

function configuredKey(legacy: string, singular: string, collection: string, prefix: string): string {
  const direct = Deno.env.get(legacy) ?? Deno.env.get(singular);
  if (direct) return direct;
  const raw = Deno.env.get(collection);
  if (raw) {
    try {
      const values = Object.values(JSON.parse(raw) as Record<string, string>);
      const match = values.find((value) => typeof value === "string" && value.startsWith(prefix));
      if (match) return match;
    } catch { /* also accept a single raw key */ }
    if (raw.startsWith(prefix)) return raw;
  }
  throw new Error(`Required Supabase server key is missing: ${legacy}`);
}

const PUBLISHABLE_KEY = configuredKey("SUPABASE_ANON_KEY", "SUPABASE_PUBLISHABLE_KEY", "SUPABASE_PUBLISHABLE_KEYS", "sb_publishable_");
const SERVER_KEY = configuredKey("SUPABASE_SERVICE_ROLE_KEY", "SUPABASE_SECRET_KEY", "SUPABASE_SECRET_KEYS", "sb_secret_");

export type MercadoPagoEnvironment = "test" | "production";

export function mercadoPagoEnvironment(): MercadoPagoEnvironment {
  const environment = Deno.env.get("MERCADOPAGO_ENVIRONMENT");
  if (environment === "test" || environment === "production") return environment;
  throw new Error("MERCADOPAGO_ENVIRONMENT must be set to test or production");
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" } });
}

export function bearer(req: Request): string {
  const value = req.headers.get("authorization") ?? "";
  return value.startsWith("Bearer ") ? value.slice(7).trim() : "";
}

export async function authenticatedUser(req: Request): Promise<{ id: string; email: string }> {
  const token = bearer(req);
  if (!token) throw new Error("UNAUTHORIZED");
  const response = await fetch(`${SUPABASE_URL}/auth/v1/user`, {
    headers: { apikey: PUBLISHABLE_KEY, authorization: `Bearer ${token}` },
  });
  if (!response.ok) throw new Error("UNAUTHORIZED");
  const user = await response.json();
  if (typeof user.id !== "string" || typeof user.email !== "string") throw new Error("ACCOUNT_EMAIL_REQUIRED");
  return { id: user.id, email: user.email };
}

export async function adminRest(path: string, method = "GET", body?: unknown, prefer?: string): Promise<any> {
  const response = await fetch(`${SUPABASE_URL}/rest/v1/${path}`, {
    method,
    headers: {
      apikey: SERVER_KEY,
      authorization: `Bearer ${SERVER_KEY}`,
      accept: "application/json",
      ...(body === undefined ? {} : { "content-type": "application/json" }),
      ...(prefer ? { prefer } : {}),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(12_000),
  });
  const text = await response.text();
  let parsed: any = null;
  try { parsed = text ? JSON.parse(text) : null; } catch { parsed = { message: text }; }
  if (!response.ok) throw new Error(`SUPABASE_${response.status}: ${parsed?.message ?? "database request failed"}`);
  return parsed;
}

export async function mercadoPago(path: string, method = "GET", body?: unknown, idempotencyKey?: string): Promise<any> {
  const accessToken = Deno.env.get("MERCADOPAGO_ACCESS_TOKEN");
  if (!accessToken) throw new Error("MERCADOPAGO_ACCESS_TOKEN is not configured");
  const environment = mercadoPagoEnvironment();
  // Current Mercado Pago test credentials for Checkout integrations also use
  // APP_USR-. Keep TEST- for legacy test credentials, but never accept it in
  // production. The configured environment remains mandatory and webhook
  // live_mode validation remains the authoritative event-environment check.
  if (environment === "test" && !accessToken.startsWith("APP_USR-") && !accessToken.startsWith("TEST-")) {
    throw new Error("MERCADOPAGO_TEST_TOKEN_REQUIRED");
  }
  if (environment === "production" && !accessToken.startsWith("APP_USR-")) {
    throw new Error("MERCADOPAGO_PRODUCTION_TOKEN_REQUIRED");
  }
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 12_000);
  try {
    const response = await fetch(`https://api.mercadopago.com${path}`, {
      method,
      headers: {
        authorization: `Bearer ${accessToken}`,
        accept: "application/json",
        ...(body === undefined ? {} : { "content-type": "application/json" }),
        ...(idempotencyKey ? { "x-idempotency-key": idempotencyKey } : {}),
      },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      signal: controller.signal,
    });
    const text = await response.text();
    let parsed: any = null;
    try { parsed = text ? JSON.parse(text) : null; } catch { parsed = { message: text }; }
    if (!response.ok) throw new Error(`MERCADOPAGO_${response.status}: ${parsed?.message ?? "subscription request failed"}`);
    return parsed;
  } finally {
    clearTimeout(timeout);
  }
}

export function monthLater(value: string): string {
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) throw new Error("Invalid payment date");
  const day = date.getUTCDate();
  date.setUTCDate(1);
  date.setUTCMonth(date.getUTCMonth() + 1);
  const lastDay = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate();
  date.setUTCDate(Math.min(day, lastDay));
  return date.toISOString();
}

export function monthPeriodEnd(preapproval: any, approvedAt: string): string {
  const next = preapproval?.next_payment_date;
  if (typeof next === "string") {
    const parsed = new Date(next);
    if (Number.isFinite(parsed.getTime()) && parsed.getTime() > Date.now()) return parsed.toISOString();
  }
  return monthLater(approvedAt);
}
