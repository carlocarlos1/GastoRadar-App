// Self-contained Supabase Edge Function. Secrets are read only from the
// function environment; never return them or include them in logs.
type Json = Record<string, any>;
type MpEnvironment = "test" | "production";

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
    },
  });
}

function configuredSupabaseUrl(): string {
  const value = Deno.env.get("SUPABASE_URL")?.trim();
  if (!value) throw new Error("SUPABASE_CONFIGURATION_MISSING");
  const url = new URL(value);
  if (url.protocol !== "https:") throw new Error("SUPABASE_CONFIGURATION_INVALID");
  return url.toString().replace(/\/$/, "");
}

function configuredServerKey(): string {
  const direct = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? Deno.env.get("SUPABASE_SECRET_KEY");
  if (direct) return direct;
  for (const name of ["SUPABASE_SECRET_KEYS", "SUPABASE_SERVICE_ROLE_KEYS"]) {
    const raw = Deno.env.get(name);
    if (!raw) continue;
    try {
      const parsed = JSON.parse(raw) as Record<string, unknown>;
      const value = Object.values(parsed).find((item) => typeof item === "string" && item.startsWith("sb_secret_"));
      if (typeof value === "string") return value;
    } catch {
      if (raw.startsWith("sb_secret_")) return raw;
    }
  }
  throw new Error("SUPABASE_SERVER_KEY_MISSING");
}

function configuredMpEnvironment(): MpEnvironment {
  const value = Deno.env.get("MERCADOPAGO_ENVIRONMENT");
  if (value === "test" || value === "production") return value;
  throw new Error("MERCADOPAGO_ENVIRONMENT_INVALID");
}

function configuredMpToken(): string {
  const value = Deno.env.get("MERCADOPAGO_ACCESS_TOKEN");
  if (!value) throw new Error("MERCADOPAGO_ACCESS_TOKEN_MISSING");
  const environment = configuredMpEnvironment();
  // Mercado Pago's current test Access Tokens for Checkout integrations use
  // APP_USR-. Keep TEST- compatibility for older test credentials. The
  // environment is still explicitly configured and webhook live_mode is
  // checked against it before any entitlement update.
  if (environment === "test" && !value.startsWith("APP_USR-") && !value.startsWith("TEST-")) {
    throw new Error("MERCADOPAGO_TEST_TOKEN_REQUIRED");
  }
  if (environment === "production" && !value.startsWith("APP_USR-")) {
    throw new Error("MERCADOPAGO_PRODUCTION_TOKEN_REQUIRED");
  }
  return value;
}

async function adminRest(path: string, method = "GET", body?: unknown, signal?: AbortSignal): Promise<any> {
  const response = await fetch(`${configuredSupabaseUrl()}/rest/v1/${path}`, {
    method,
    headers: {
      apikey: configuredServerKey(),
      authorization: `Bearer ${configuredServerKey()}`,
      accept: "application/json",
      ...(body === undefined ? {} : { "content-type": "application/json" }),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    ...(signal ? { signal } : {}),
  });
  const raw = await response.text();
  let payload: any = null;
  try {
    payload = raw ? JSON.parse(raw) : null;
  } catch {
    payload = null;
  }
  if (!response.ok) throw new Error(`SUPABASE_HTTP_${response.status}`);
  return payload;
}

async function mercadoPago(path: string, headers: Record<string, string> = {}, signal?: AbortSignal): Promise<any> {
  const response = await fetch(`https://api.mercadopago.com${path}`, {
    headers: {
      authorization: `Bearer ${configuredMpToken()}`,
      accept: "application/json",
      ...headers,
    },
    ...(signal ? { signal } : {}),
  });
  const raw = await response.text();
  let payload: any = null;
  try {
    payload = raw ? JSON.parse(raw) : null;
  } catch {
    payload = null;
  }
  if (!response.ok) throw new Error(`MERCADOPAGO_HTTP_${response.status}`);
  if (!payload || typeof payload !== "object") throw new Error("MERCADOPAGO_INVALID_RESPONSE");
  return payload;
}

function nonEmptyString(value: unknown): string {
  return typeof value === "string" || typeof value === "number" ? String(value).trim() : "";
}

function exactIdentifier(value: unknown): string {
  // JSON numbers above the safe-integer range may already have been rounded.
  // In that case use the signed URL parameter and verify it against the API.
  if (typeof value === "number" && !Number.isSafeInteger(value)) return "";
  return nonEmptyString(value);
}

function exactNotificationId(value: unknown): string {
  if (typeof value === "number" && !Number.isSafeInteger(value)) return "";
  const id = nonEmptyString(value);
  return /^\d{1,40}$/.test(id) ? id : "";
}

function skipJsonWhitespace(raw: string, start: number): number {
  while (start < raw.length && /\s/.test(raw[start])) start++;
  return start;
}

function jsonStringEnd(raw: string, start: number): number {
  if (raw[start] !== '"') throw new Error("INVALID_JSON_STRING");
  for (let i = start + 1; i < raw.length; i++) {
    if (raw[i] === "\\") { i++; continue; }
    if (raw[i] === '"') return i + 1;
  }
  throw new Error("INVALID_JSON_STRING");
}

function jsonValueEnd(raw: string, start: number): number {
  if (raw[start] === '"') return jsonStringEnd(raw, start);
  if (raw[start] === "{" || raw[start] === "[") {
    const stack: string[] = [raw[start] === "{" ? "}" : "]"];
    for (let i = start + 1; i < raw.length; i++) {
      if (raw[i] === '"') { i = jsonStringEnd(raw, i) - 1; continue; }
      if (raw[i] === "{") stack.push("}");
      else if (raw[i] === "[") stack.push("]");
      else if (raw[i] === "}" || raw[i] === "]") {
        if (stack.pop() !== raw[i]) throw new Error("INVALID_JSON_NESTING");
        if (stack.length === 0) return i + 1;
      }
    }
    throw new Error("INVALID_JSON_VALUE");
  }
  let end = start;
  while (end < raw.length && raw[end] !== "," && raw[end] !== "}" && raw[end] !== "]") end++;
  return end;
}

function topLevelJsonValue(raw: string, wanted: string): string | null {
  let cursor = skipJsonWhitespace(raw, 0);
  if (raw[cursor++] !== "{") return null;
  while (cursor < raw.length) {
    cursor = skipJsonWhitespace(raw, cursor);
    if (raw[cursor] === "}") return null;
    const keyEnd = jsonStringEnd(raw, cursor);
    const key = JSON.parse(raw.slice(cursor, keyEnd));
    cursor = skipJsonWhitespace(raw, keyEnd);
    if (raw[cursor++] !== ":") throw new Error("INVALID_JSON_OBJECT");
    cursor = skipJsonWhitespace(raw, cursor);
    const valueStart = cursor;
    const valueEnd = jsonValueEnd(raw, valueStart);
    if (key === wanted) return raw.slice(valueStart, valueEnd);
    cursor = skipJsonWhitespace(raw, valueEnd);
    if (raw[cursor] === ",") cursor++;
    else if (raw[cursor] === "}") return null;
    else throw new Error("INVALID_JSON_OBJECT");
  }
  return null;
}

function exactTopLevelNotificationId(raw: string, parsed: unknown): string {
  const token = topLevelJsonValue(raw, "id");
  if (!token) return exactNotificationId(parsed);
  const value = token.startsWith('"') ? JSON.parse(token) : token;
  const id = nonEmptyString(value);
  return /^\d{1,40}$/.test(id) ? id : "";
}

function parseSignature(value: string): { ts: string; v1: string } | null {
  const fields = new Map<string, string>();
  for (const item of value.split(",")) {
    const separator = item.indexOf("=");
    if (separator < 1) continue;
    const key = item.slice(0, separator).trim();
    if ((key === "ts" || key === "v1") && fields.has(key)) return null;
    fields.set(key, item.slice(separator + 1).trim());
  }
  const ts = fields.get("ts") ?? "";
  const v1 = fields.get("v1") ?? "";
  if (!/^\d{1,20}$/.test(ts) || !/^[0-9a-f]{64}$/i.test(v1)) return null;
  return { ts, v1 };
}

async function validWebhookSignature(req: Request, dataId: string): Promise<boolean> {
  const secret = Deno.env.get("MERCADOPAGO_WEBHOOK_SECRET");
  const requestId = req.headers.get("x-request-id") ?? "";
  const parsed = parseSignature(req.headers.get("x-signature") ?? "");
  if (!secret || !requestId || requestId !== requestId.trim() || !dataId || !parsed) return false;

  // Mercado Pago signs the data.id query parameter, not the request body.
  // The caller supplies only the URL value here after requiring it below.
  const manifest = `id:${dataId};request-id:${requestId};ts:${parsed.ts};`;
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["verify"],
  );
  const signature = new Uint8Array(parsed.v1.match(/.{2}/g)!.map((byte) => Number.parseInt(byte, 16)));
  return crypto.subtle.verify("HMAC", key, signature, new TextEncoder().encode(manifest));
}

function paymentStatus(payment: Json): string {
  const status = nonEmptyString(payment.status).toLowerCase();
  const detail = nonEmptyString(payment.status_detail).toLowerCase();
  const charge = Number(payment.transaction_amount);
  const refunded = Number(payment.transaction_amount_refunded);
  const fullRefundAmount = Number.isFinite(refunded) && refunded >= 9 && charge === 9;
  // Partial refunds retain payment status `approved` and must not revoke the
  // subscription. Only a full amount confirmed by the official payment API
  // can be passed to the RPC as refunded.
  if (status === "refunded" || detail === "bpp_refunded") {
    if (payment.currency_id !== "BRL" || charge !== 9 || !fullRefundAmount) {
      throw new Error("FULL_REFUND_NOT_CONFIRMED");
    }
    return "refunded";
  }
  if (["approved", "pending", "in_process", "authorized", "rejected", "cancelled", "canceled", "charged_back", "in_mediation"].includes(status)) {
    return status;
  }
  throw new Error("MERCADOPAGO_PAYMENT_STATUS_UNSUPPORTED");
}

function subscriptionStatus(preapproval: Json, hasPaidPeriod: boolean): string {
  const value = nonEmptyString(preapproval.status).toLowerCase();
  if (value === "cancelled" || value === "canceled") return "canceled";
  if (value === "paused") return "paused";
  if (value === "authorized") return "active";
  if (value === "pending") return hasPaidPeriod ? "active" : "pending";
  throw new Error("MERCADOPAGO_SUBSCRIPTION_STATUS_UNSUPPORTED");
}

function planMatches(preapproval: Json): boolean {
  const recurring = preapproval.auto_recurring;
  return Number(recurring?.transaction_amount) === 9
    && recurring?.currency_id === "BRL"
    && Number(recurring?.frequency) === 1
    && recurring?.frequency_type === "months"
    && recurring?.free_trial == null;
}

function iso(value: unknown): string | null {
  if (typeof value !== "string" || value.trim() === "") return null;
  const date = new Date(value);
  return Number.isFinite(date.getTime()) ? date.toISOString() : null;
}

function monthLater(value: string): string {
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) throw new Error("INVALID_PAYMENT_DATE");
  const day = date.getUTCDate();
  date.setUTCDate(1);
  date.setUTCMonth(date.getUTCMonth() + 1);
  const lastDay = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate();
  date.setUTCDate(Math.min(day, lastDay));
  return date.toISOString();
}

function billingPeriod(preapproval: Json, paymentAt: string): { start: string; end: string } {
  const start = iso(paymentAt);
  if (!start) throw new Error("INVALID_PAYMENT_DATE");
  const fallback = monthLater(start);
  const candidate = iso(preapproval.next_payment_date);
  const fallbackTime = Date.parse(fallback);
  const candidateTime = candidate ? Date.parse(candidate) : NaN;
  // Use Mercado Pago's next bill date only when it represents approximately
  // the next monthly period. Reject anomalously long periods instead of
  // granting excess access; a missing date falls back to one calendar month.
  const end = candidate && candidateTime > Date.parse(start) && candidateTime <= fallbackTime + 24 * 60 * 60 * 1000
    ? candidate
    : fallback;
  if (Date.parse(end) <= Date.parse(start)) throw new Error("INVALID_BILLING_PERIOD");
  return { start, end };
}

function paymentIdFromAuthorizedCharge(charge: Json): string {
  return exactIdentifier(charge.payment_id)
    || exactIdentifier(charge.payment?.id)
    || exactIdentifier(charge.payment?.payment_id);
}

async function getSellerId(signal?: AbortSignal): Promise<string> {
  const seller = await mercadoPago("/users/me", {}, signal);
  const id = nonEmptyString(seller.id);
  if (!/^\d+$/.test(id)) throw new Error("MERCADOPAGO_SELLER_ID_UNAVAILABLE");
  return id;
}

async function getChargeback(chargebackId: string, sellerId: string, signal?: AbortSignal): Promise<Json> {
  return await mercadoPago(`/v1/chargebacks/${encodeURIComponent(chargebackId)}`, { "x-caller-id": sellerId }, signal);
}

function chargebackContainsPayment(chargeback: Json, paymentId: string): boolean {
  const linkedPayments = Array.isArray(chargeback.payments)
    ? chargeback.payments.map((item: unknown) => exactIdentifier(typeof item === "object" && item !== null ? (item as Json).id ?? (item as Json).payment_id : item)).filter(Boolean)
    : [];
  return linkedPayments.includes(paymentId);
}

async function searchChargebacksForPayment(paymentId: string, sellerId: string, environment: MpEnvironment, signal?: AbortSignal): Promise<Json[]> {
  const pageSize = 10;
  const maxPages = 2;
  const found: Json[] = [];
  for (let page = 0; page < maxPages; page++) {
    const query = new URLSearchParams({
      payment_id: paymentId,
      offset: String(page * pageSize),
      limit: String(pageSize),
    });
    const result = await mercadoPago(`/v1/chargebacks/search?${query.toString()}`, { "x-caller-id": sellerId }, signal);
    const batch = Array.isArray(result?.results) ? result.results : null;
    if (!batch) throw new Error("CHARGEBACK_SEARCH_RESPONSE_INVALID");
    for (const item of batch) {
      if (!item || typeof item !== "object") continue;
      const caseId = exactIdentifier((item as Json).id);
      if (!caseId) throw new Error("CHARGEBACK_SEARCH_CASE_ID_MISSING");
      // Search is filtered by payment_id; fetch each complete case and verify
      // its official payments list before using coverage_applied.
      const fullCase = await getChargeback(caseId, sellerId, signal);
      if (exactIdentifier(fullCase.id) !== caseId) throw new Error("CHARGEBACK_ID_MISMATCH");
      if (!isLiveModeConsistent(environment, fullCase.live_mode)) throw new Error("CHARGEBACK_ENVIRONMENT_MISMATCH");
      if (chargebackContainsPayment(fullCase, paymentId)) found.push(fullCase);
    }
    const total = Number(result?.paging?.total);
    if (!Number.isFinite(total) || total < 0) throw new Error("CHARGEBACK_SEARCH_PAGING_INVALID");
    if ((page + 1) * pageSize >= total || batch.length < pageSize) return found;
  }
  throw new Error("CHARGEBACK_SEARCH_PAGINATION_LIMIT");
}

async function resolveChargebackForPaymentId(paymentId: string, payment: Json, sellerId: string, environment: MpEnvironment, signal?: AbortSignal, forceQuery = false): Promise<string> {
  const currentStatus = nonEmptyString(payment.status).toLowerCase();
  if (currentStatus !== "charged_back" && !forceQuery) {
    return currentStatus;
  }
  if (environment !== "production") {
    throw new Error("CHARGEBACK_CASE_REQUIRES_PRODUCTION_API");
  }
  const cases = await searchChargebacksForPayment(paymentId, sellerId, environment, signal);
  if (cases.length === 0) {
    if (currentStatus === "charged_back" || forceQuery) throw new Error("CONFIRMED_CHARGEBACK_CASE_NOT_FOUND");
    return currentStatus;
  }
  if (Number(payment.transaction_amount) !== 9 || payment.currency_id !== "BRL") return "unrelated_chargeback";
  const fullSubscriptionCases = cases.filter((item) =>
    nonEmptyString(item.currency).toUpperCase() === "BRL" && Number(item.amount) === 9
  );
  if (fullSubscriptionCases.length === 0) return "unrelated_chargeback";
  // Official documentation defines coverage_applied only after resolution:
  // null is still under review, true favors the seller, false favors the payer.
  if (fullSubscriptionCases.some((item) => item.coverage_applied === false)) return "charged_back";
  if (fullSubscriptionCases.some((item) => item.coverage_applied === null)) return "in_mediation";
  if (fullSubscriptionCases.every((item) => item.coverage_applied === true)) return "approved";
  throw new Error("CHARGEBACK_OUTCOME_UNVERIFIABLE");
}

function resolveChargebackStatus(chargeback: Json, verifiedPaymentStatus: string): string {
  if (verifiedPaymentStatus === "refunded") return "refunded";
  if (chargeback.coverage_applied === null) return "in_mediation";
  if (chargeback.coverage_applied === false) {
    // Mercado Pago documents false as a resolved decision against the seller.
    return "charged_back";
  }
  if (chargeback.coverage_applied === true) {
    // Coverage applied means the outcome favored the seller. A payment API
    // response still in mediation/charged_back is reconciled as approved only
    // after this independently fetched case confirms that favorable outcome.
    if (!["approved", "charged_back", "in_mediation"].includes(verifiedPaymentStatus)) {
      throw new Error("CHARGEBACK_FAVORABLE_PAYMENT_STATE_UNEXPECTED");
    }
    return "approved";
  }
  throw new Error("CHARGEBACK_RESOLUTION_UNVERIFIABLE");
}

function statusForRpc(preapproval: Json, verifiedPaymentStatus: string): string {
  const status = nonEmptyString(preapproval.status).toLowerCase();
  if (status === "cancelled" || status === "canceled") return "canceled";
  if (status === "paused") return "paused";
  if (verifiedPaymentStatus === "approved") return "active";
  if (status === "pending") return "pending";
  return "past_due";
}

async function findEntitlement(subscriptionId: string, externalReference: string, signal?: AbortSignal): Promise<Json | null> {
  const baseSelect = "user_id,plan,status,provider,provider_subscription_id,provider_external_reference,current_period_end,last_payment_id,last_payment_at,last_payment_status";
  const exactQuery = new URLSearchParams({
    select: baseSelect,
    provider: "eq.mercadopago",
    provider_subscription_id: `eq.${subscriptionId}`,
    provider_external_reference: `eq.${externalReference}`,
    limit: "1",
  });
  const exactRows = await adminRest(`gasto_radar_entitlements?${exactQuery.toString()}`, "GET", undefined, signal);
  if (Array.isArray(exactRows) && exactRows.length > 0) return exactRows[0];
  // The reserved row may not have provider_subscription_id linked yet (a
  // partial failure in the create function can leave the row with a null
  // subscription id). Match by the server-generated external reference so a
  // verified event can link the subscription id onto the correct user's
  // entitlement. The caller still verifies user/seller/plan ownership.
  const refQuery = new URLSearchParams({
    select: baseSelect,
    provider: "eq.mercadopago",
    provider_external_reference: `eq.${externalReference}`,
    limit: "1",
  });
  const refRows = await adminRest(`gasto_radar_entitlements?${refQuery.toString()}`, "GET", undefined, signal);
  return Array.isArray(refRows) ? refRows[0] ?? null : null;
}

function userIdFromExternalReference(reference: string): string | null {
  const match = /^gasto-radar-pro:([0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}):[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.exec(reference);
  return match ? match[1].toLowerCase() : null;
}

async function findEntitlementByUserId(userId: string, signal?: AbortSignal): Promise<Json | null> {
  const query = new URLSearchParams({
    select: "user_id,provider,provider_subscription_id,provider_external_reference",
    user_id: `eq.${userId}`,
    limit: "1",
  });
  const rows = await adminRest(`gasto_radar_entitlements?${query.toString()}`, "GET", undefined, signal);
  return Array.isArray(rows) ? rows[0] ?? null : null;
}

function isLiveModeConsistent(environment: MpEnvironment, liveMode: unknown): boolean {
  if (typeof liveMode !== "boolean") return false;
  return environment === "production" ? liveMode : !liveMode;
}

function assertSellerOwnsSubscription(preapproval: Json, sellerId: string): void {
  if (nonEmptyString(preapproval.collector_id) !== sellerId) {
    throw new Error("SUBSCRIPTION_SELLER_MISMATCH");
  }
}

function assertPaymentBelongsToSeller(payment: Json, sellerId: string): void {
  if (nonEmptyString(payment.collector_id) !== sellerId) {
    throw new Error("PAYMENT_SELLER_MISMATCH");
  }
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);

  let rawBody: string;
  let notification: Json;
  try {
    rawBody = await req.text();
    notification = JSON.parse(rawBody);
  } catch {
    return json({ error: "invalid_json" }, 400);
  }
  if (!notification || typeof notification !== "object" || Array.isArray(notification)) {
    return json({ error: "invalid_notification" }, 400);
  }

  if (!Deno.env.get("MERCADOPAGO_WEBHOOK_SECRET")) {
    return json({ error: "webhook_configuration_missing" }, 503);
  }

  const url = new URL(req.url);
  const queryDataId = nonEmptyString(url.searchParams.get("data.id"));
  const bodyDataId = exactIdentifier(notification.data?.id);
  if (!queryDataId) return json({ error: "missing_signed_resource_id" }, 400);
  if (queryDataId && bodyDataId && queryDataId !== bodyDataId) {
    return json({ error: "notification_resource_mismatch" }, 400);
  }
  const dataId = queryDataId;
  let signatureValid = false;
  try { signatureValid = !!dataId && await validWebhookSignature(req, dataId); }
  catch { return json({ error: "webhook_signature_validation_unavailable" }, 503); }
  if (!signatureValid) {
    return json({ error: "invalid_signature" }, 401);
  }

  const eventId = exactTopLevelNotificationId(rawBody, notification.id);
  const eventType = nonEmptyString(notification.type ?? url.searchParams.get("type") ?? url.searchParams.get("topic"));
  if (!eventId || eventId.length > 200 || !eventType || eventType.length > 100) {
    return json({ error: "invalid_event_identity" }, 400);
  }

  let environment: MpEnvironment;
  try {
    environment = configuredMpEnvironment();
    configuredMpToken();
    configuredSupabaseUrl();
    configuredServerKey();
  } catch {
    return json({ error: "webhook_configuration_missing" }, 503);
  }
  if (!isLiveModeConsistent(environment, notification.live_mode)) {
    return json({ error: "credential_environment_mismatch" }, 403);
  }

  const isSubscriptionEvent = eventType === "subscription_preapproval";
  const isAuthorizedPaymentEvent = eventType === "subscription_authorized_payment";
  const isPaymentEvent = eventType === "payment";
  const isChargebackEvent = eventType === "topic_chargebacks_wh" || eventType === "chargebacks";
  const isLegacyClaimEvent = eventType === "topic_claims_integration_wh" || eventType === "claim";

  if (!isSubscriptionEvent && !isAuthorizedPaymentEvent && !isPaymentEvent && !isChargebackEvent && !isLegacyClaimEvent) {
    return json({ received: true, ignored: true, reason: "unsupported_event_type" });
  }

  try {
    const signal = AbortSignal.timeout(18_000);
    let preapproval: Json;
    let verifiedPayment: Json | null = null;
    let verifiedChargeback: Json | null = null;
    let verifiedClaim: Json | null = null;
    let apiPaymentStatus: string | null = null;
    let appliedPaymentStatus: string | null = null;
    let paymentId: string | null = null;
    let paymentAt: string | null = null;
    let periodStart: string | null = null;
    let periodEnd: string | null = null;
    const sellerId = await getSellerId(signal);
    const notificationSellerId = nonEmptyString(notification.user_id);
    if (notificationSellerId && notificationSellerId !== sellerId) {
      return json({ error: "notification_seller_mismatch" }, 403);
    }

    if (isSubscriptionEvent) {
      preapproval = await mercadoPago(`/preapproval/${encodeURIComponent(dataId)}`, {}, signal);
    } else if (isAuthorizedPaymentEvent) {
      const authorizedCharge = await mercadoPago(`/authorized_payments/${encodeURIComponent(dataId)}`, {}, signal);
      if (exactIdentifier(authorizedCharge.id) !== dataId) throw new Error("AUTHORIZED_PAYMENT_ID_MISMATCH");
      paymentId = paymentIdFromAuthorizedCharge(authorizedCharge);
      if (!paymentId) throw new Error("AUTHORIZED_PAYMENT_ID_MISSING");
      verifiedPayment = await mercadoPago(`/v1/payments/${encodeURIComponent(paymentId)}`, {}, signal);
      if (exactIdentifier(verifiedPayment.id) !== paymentId) throw new Error("AUTHORIZED_PAYMENT_ID_MISMATCH");
      if (!isLiveModeConsistent(environment, verifiedPayment.live_mode)) throw new Error("PAYMENT_ENVIRONMENT_MISMATCH");
      assertPaymentBelongsToSeller(verifiedPayment, sellerId);
      if (nonEmptyString(authorizedCharge.preapproval_id) !== nonEmptyString(verifiedPayment.preapproval_id)) {
        throw new Error("AUTHORIZED_PAYMENT_SUBSCRIPTION_MISMATCH");
      }
      preapproval = await mercadoPago(`/preapproval/${encodeURIComponent(nonEmptyString(authorizedCharge.preapproval_id))}`, {}, signal);
    } else if (isPaymentEvent) {
      verifiedPayment = await mercadoPago(`/v1/payments/${encodeURIComponent(dataId)}`, {}, signal);
      if (!isLiveModeConsistent(environment, verifiedPayment.live_mode)) throw new Error("PAYMENT_ENVIRONMENT_MISMATCH");
      assertPaymentBelongsToSeller(verifiedPayment, sellerId);
      paymentId = exactIdentifier(verifiedPayment.id);
      const subscriptionId = nonEmptyString(verifiedPayment.preapproval_id);
      if (!paymentId || paymentId !== dataId || !subscriptionId) throw new Error("PAYMENT_SUBSCRIPTION_REFERENCE_MISSING");
      preapproval = await mercadoPago(`/preapproval/${encodeURIComponent(subscriptionId)}`, {}, signal);
    } else if (isChargebackEvent) {
      if (environment !== "production") {
        // Chargeback case resolution is documented for production credentials.
        // Acknowledge test notifications without changing access or retrying forever.
        return json({ received: true, ignored: true, reason: "chargeback_resolution_not_supported_in_test_environment" });
      }
      verifiedChargeback = await getChargeback(dataId, sellerId, signal);
      if (exactIdentifier(verifiedChargeback.id) !== dataId) throw new Error("CHARGEBACK_ID_MISMATCH");
      if (!isLiveModeConsistent(environment, verifiedChargeback.live_mode)) throw new Error("CHARGEBACK_ENVIRONMENT_MISMATCH");
      const notificationPaymentId = exactIdentifier(notification.data?.payment_id);
      const casePayments = Array.isArray(verifiedChargeback.payments)
        ? verifiedChargeback.payments.map((value: unknown) => exactIdentifier(value)).filter(Boolean)
        : [];
      paymentId = notificationPaymentId || (casePayments.length === 1 ? casePayments[0] : "");
      if (!paymentId || !chargebackContainsPayment(verifiedChargeback, paymentId)) {
        throw new Error("CHARGEBACK_PAYMENT_REFERENCE_MISMATCH");
      }
      verifiedPayment = await mercadoPago(`/v1/payments/${encodeURIComponent(paymentId)}`, {}, signal);
      if (exactIdentifier(verifiedPayment.id) !== paymentId) throw new Error("CHARGEBACK_PAYMENT_ID_MISMATCH");
      if (!isLiveModeConsistent(environment, verifiedPayment.live_mode)) throw new Error("PAYMENT_ENVIRONMENT_MISMATCH");
      assertPaymentBelongsToSeller(verifiedPayment, sellerId);
      if (nonEmptyString(verifiedChargeback.currency).toUpperCase() !== "BRL"
        || Number(verifiedChargeback.amount) !== 9) {
        return json({ received: true, ignored: true, reason: "chargeback_amount_is_not_full_subscription_fee" });
      }
      const subscriptionId = nonEmptyString(verifiedPayment.preapproval_id);
      if (!subscriptionId) throw new Error("CHARGEBACK_PAYMENT_NOT_SUBSCRIPTION");
      preapproval = await mercadoPago(`/preapproval/${encodeURIComponent(subscriptionId)}`, {}, signal);
    } else {
      // Claims notifications use data.id as claim_id. Fetch the official claim
      // resource first; never trust a payment identifier supplied by the event.
      verifiedClaim = await mercadoPago(`/post-purchase/v1/claims/${encodeURIComponent(dataId)}`, {}, signal);
      if (exactIdentifier(verifiedClaim.id) !== dataId) throw new Error("CLAIM_ID_MISMATCH");
      if (nonEmptyString(verifiedClaim.resource).toLowerCase() !== "payment") {
        return json({ received: true, ignored: true, reason: "claim_resource_is_not_payment" });
      }
      const originalPaymentId = exactIdentifier(verifiedClaim.resource_id);
      if (!/^\d+$/.test(originalPaymentId)) {
        return json({ received: true, ignored: true, reason: "claim_payment_reference_invalid" });
      }
      verifiedPayment = await mercadoPago(`/v1/payments/${encodeURIComponent(originalPaymentId)}`, {}, signal);
      if (!isLiveModeConsistent(environment, verifiedPayment.live_mode)) throw new Error("PAYMENT_ENVIRONMENT_MISMATCH");
      assertPaymentBelongsToSeller(verifiedPayment, sellerId);
      paymentId = exactIdentifier(verifiedPayment.id);
      if (!paymentId || paymentId !== originalPaymentId) throw new Error("CLAIM_PAYMENT_ID_MISMATCH");
      const subscriptionId = nonEmptyString(verifiedPayment.preapproval_id);
      if (!subscriptionId) {
        return json({ received: true, ignored: true, reason: "claim_not_linked_to_subscription" });
      }
      preapproval = await mercadoPago(`/preapproval/${encodeURIComponent(subscriptionId)}`, {}, signal);
    }

    const subscriptionId = nonEmptyString(preapproval.id);
    const externalReference = nonEmptyString(preapproval.external_reference);
    assertSellerOwnsSubscription(preapproval, sellerId);
    if (!subscriptionId || subscriptionId !== nonEmptyString(
      verifiedPayment?.preapproval_id ?? verifiedChargeback?.preapproval_id ?? preapproval.id,
    ) && (isPaymentEvent || isAuthorizedPaymentEvent || isChargebackEvent || isLegacyClaimEvent)) {
      throw new Error("SUBSCRIPTION_RESOURCE_MISMATCH");
    }
    if (!externalReference || !planMatches(preapproval)) {
      return json({ error: "subscription_does_not_match_plan" }, 422);
    }

    const linkedUserId = userIdFromExternalReference(externalReference);
    if (!linkedUserId) return json({ error: "external_reference_invalid" }, 422);
    let entitlement = await findEntitlement(subscriptionId, externalReference, signal);
    if (!entitlement) {
      const currentForUser = await findEntitlementByUserId(linkedUserId, signal);
      const currentReference = nonEmptyString(currentForUser?.provider_external_reference);
      if (currentForUser && currentReference !== externalReference) {
        // A newer checkout replaced this expired/cancelled subscription in the
        // single entitlement row. A delayed event for the old reference is
        // stale and must not retry forever or touch the new subscription.
        return json({ received: true, ignored: true, reason: "stale_subscription_reference" });
      }
      if (currentForUser && currentReference === externalReference && !currentForUser.provider_subscription_id) {
        // The initial webhook can beat the create function's final DB write.
        // Keep it retryable while the reserved row is being linked.
        return json({ error: "subscription_not_yet_linked" }, 503);
      }
      if (currentForUser && currentReference === externalReference) {
        return json({ error: "subscription_id_mismatch" }, 422);
      }
      // The user/entitlement was removed. The API resource is authenticated,
      // but there is no longer an account row to change.
      return json({ received: true, ignored: true, reason: "entitlement_no_longer_exists" });
    }
    if (entitlement.provider !== "mercadopago"
      || nonEmptyString(entitlement.user_id).toLowerCase() !== linkedUserId
      || nonEmptyString(entitlement.provider_external_reference) !== externalReference) {
      return json({ error: "entitlement_subscription_mismatch" }, 422);
    }
    // Allow linking a reserved row whose subscription id is not yet stored;
    // otherwise the stored subscription id must match the verified resource.
    const storedSubscriptionId = nonEmptyString(entitlement.provider_subscription_id);
    if (storedSubscriptionId && storedSubscriptionId !== subscriptionId) {
      return json({ error: "entitlement_subscription_mismatch" }, 422);
    }

    if (verifiedPayment) {
      assertPaymentBelongsToSeller(verifiedPayment, sellerId);
      if (Number(verifiedPayment.transaction_amount) !== 9 || verifiedPayment.currency_id !== "BRL") {
        return json({ error: "payment_does_not_match_plan" }, 422);
      }
      const linkedSubscriptionId = nonEmptyString(verifiedPayment.preapproval_id);
      if (!linkedSubscriptionId || linkedSubscriptionId !== subscriptionId) {
        return json({ error: "payment_subscription_mismatch" }, 422);
      }
      const paymentReference = nonEmptyString(verifiedPayment.external_reference);
      if (paymentReference && paymentReference !== externalReference) {
        return json({ error: "payment_reference_mismatch" }, 422);
      }
      apiPaymentStatus = paymentStatus(verifiedPayment);
      paymentId = exactIdentifier(verifiedPayment.id);
      paymentAt = iso(verifiedPayment.date_approved) ?? iso(verifiedPayment.date_created);
      if (!paymentId || !paymentAt) throw new Error("PAYMENT_ID_OR_TIMESTAMP_MISSING");

      if (verifiedChargeback) {
        appliedPaymentStatus = resolveChargebackStatus(verifiedChargeback, apiPaymentStatus);
      } else if (apiPaymentStatus === "charged_back") {
        appliedPaymentStatus = await resolveChargebackForPaymentId(paymentId, verifiedPayment, sellerId, environment, signal);
        if (appliedPaymentStatus === "unrelated_chargeback") {
          return json({ received: true, ignored: true, reason: "chargeback_is_not_full_subscription_fee" });
        }
      } else if (isLegacyClaimEvent) {
        const claimStatus = nonEmptyString(verifiedClaim?.status).toLowerCase();
        const claimType = nonEmptyString(verifiedClaim?.type).toLowerCase();
        if (apiPaymentStatus === "refunded") {
          appliedPaymentStatus = "refunded";
        } else if (apiPaymentStatus === "charged_back" || (claimStatus === "closed" && claimType === "mediations")) {
          appliedPaymentStatus = await resolveChargebackForPaymentId(
            paymentId,
            verifiedPayment,
            sellerId,
            environment,
            signal,
            true,
          );
          if (appliedPaymentStatus === "unrelated_chargeback") {
            return json({ received: true, ignored: true, reason: "claim_has_no_full_subscription_chargeback" });
          }
        } else if (apiPaymentStatus === "in_mediation"
          || (claimStatus === "opened" && claimType === "mediations")) {
          // Claims mark the payment as under review but do not revoke Pro.
          appliedPaymentStatus = "in_mediation";
        } else {
          // A closed/non-mediation claim without a confirmed refund or
          // chargeback is not sufficient to change this entitlement.
          return json({ received: true, ignored: true, reason: "claim_has_no_confirmed_payment_reversal" });
        }
      } else {
        appliedPaymentStatus = apiPaymentStatus;
      }

      if (appliedPaymentStatus === "approved") {
        const period = billingPeriod(preapproval, paymentAt);
        periodStart = period.start;
        periodEnd = period.end;
      }
    }

    const hasCurrentPaidPeriod = entitlement.plan === "pro"
      && entitlement.last_payment_status === "approved"
      && typeof entitlement.current_period_end === "string"
      && Date.parse(entitlement.current_period_end) > Date.now();
    const status = appliedPaymentStatus === null
      ? subscriptionStatus(preapproval, hasCurrentPaidPeriod)
      : statusForRpc(preapproval, appliedPaymentStatus);

    const result = await adminRest("rpc/gasto_radar_apply_mp_event", "POST", {
      p_event_id: eventId,
      p_event_type: eventType,
      p_resource_id: dataId,
      p_user_id: entitlement.user_id,
      p_subscription_id: subscriptionId,
      p_external_reference: externalReference,
      p_status: status,
      p_payment_status: appliedPaymentStatus,
      p_payment_id: paymentId,
      p_payment_at: paymentAt,
      p_period_start: periodStart,
      p_period_end: periodEnd,
    }, signal);

    if (typeof result !== "boolean") throw new Error("SUPABASE_RPC_RETURN_TYPE_INVALID");
    return json({ received: true, applied: result, duplicate_or_stale: !result });
  } catch {
    // Return 503 to ask Mercado Pago to retry. Never include provider errors,
    // request payloads, Access Tokens, webhook secrets, or admin keys in logs.
    console.error("mp-webhook processing failed");
    return json({ error: "webhook_processing_failed" }, 503);
  }
});
