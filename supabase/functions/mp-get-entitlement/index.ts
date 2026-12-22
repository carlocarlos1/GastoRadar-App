import { adminRest, authenticatedUser, json, mercadoPago } from "../_shared/common.ts";

function nonEmptyString(value: unknown): string {
  return typeof value === "string" || typeof value === "number" ? String(value).trim() : "";
}

function sellerId(value: unknown): string {
  const id = typeof value === "string" || typeof value === "number" ? String(value) : "";
  if (!/^\d+$/.test(id)) throw new Error("MERCADOPAGO_SELLER_ID_UNAVAILABLE");
  return id;
}

function matchesPlan(recurring: any): boolean {
  return Number(recurring?.transaction_amount) === 9
    && recurring?.currency_id === "BRL"
    && Number(recurring?.frequency) === 1
    && recurring?.frequency_type === "months"
    && recurring?.free_trial == null;
}

function userIdFromExternalReference(reference: string): string | null {
  const match = /^gasto-radar-pro:([0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}):[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.exec(reference);
  return match ? match[1].toLowerCase() : null;
}

function iso(value: unknown): string | null {
  if (typeof value !== "string" || value.trim() === "") return null;
  const date = new Date(value);
  return Number.isFinite(date.getTime()) ? date.toISOString() : null;
}

function monthLater(value: string): string {
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) throw new Error("INVALID_DATE");
  const day = date.getUTCDate();
  date.setUTCDate(1);
  date.setUTCMonth(date.getUTCMonth() + 1);
  const lastDay = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate();
  date.setUTCDate(Math.min(day, lastDay));
  return date.toISOString();
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  let user: { id: string; email: string };
  try { user = await authenticatedUser(req); }
  catch { return json({ error: "unauthorized" }, 401); }
  try {
    const select = "plan,status,provider,provider_subscription_id,provider_external_reference,current_period_end,last_payment_status";
    const rows = await adminRest(`gasto_radar_entitlements?select=${encodeURIComponent(select)}&user_id=eq.${encodeURIComponent(user.id)}&limit=1`);
    let row: any = Array.isArray(rows) ? rows[0] : null;

    // Reconciliation: a reserved row (provider_subscription_id IS NULL) has an
    // approved Mercado Pago subscription that the webhook could not link (the
    // create function's final write never persisted the subscription id).
    // Query the official API by the server-generated external reference and,
    // only when the preapproval is confirmed (authorized), seller-owned and
    // plan-matching, and when the payment is confirmed (status=approved with
    // exact amount and currency), apply it through the service-role RPC.
    const reference = nonEmptyString(row?.provider_external_reference);
    const storedSubscriptionId = nonEmptyString(row?.provider_subscription_id);
    if (row && reference.startsWith(`gasto-radar-pro:${user.id}:`) && !storedSubscriptionId && userIdFromExternalReference(reference) === user.id.toLowerCase()) {
      const expectedSellerId = sellerId((await mercadoPago("/users/me"))?.id);
      const search = await mercadoPago(`/preapproval/search?external_reference=${encodeURIComponent(reference)}`);
      const items = Array.isArray(search?.results) ? search.results : [];
      const match = items.find((item: any) =>
        nonEmptyString(item?.external_reference) === reference
        && sellerId(item?.collector_id) === expectedSellerId
        && matchesPlan(item?.auto_recurring)
      );
      if (match?.id && nonEmptyString(match.status).toLowerCase() === "authorized") {
        // Verify actual payment was approved (not just authorized/settled).
        // Only when payment status is exactly "approved" with transaction_amount=9 and currency_id="BRL"
        // do we grant Pro access. This prevents granting Pro when only the subscription
        // is authorized but no real payment has been captured yet.
        const paymentSearch = await mercadoPago(`/v1/payments/search?preapproval_id=${match.id}`);
        const paymentResults = Array.isArray(paymentSearch?.results) ? paymentSearch.results : [];
        const paymentMatch = paymentResults.find((p: any) =>
          nonEmptyString(p?.preapproval_id) === match.id
          && sellerId(p?.collector_id) === expectedSellerId
        );
        // Concede Pro apenas se o pagamento real tiver status "approved"
        // com transaction_amount === 9 e currency_id === "BRL".
        const paymentApproved = paymentMatch?.status === "approved"
          && Number(paymentMatch?.transaction_amount) === 9
          && paymentMatch?.currency_id === "BRL";
        if (paymentApproved) {
          const subscriptionId = String(match.id);
          const now = new Date().toISOString();
          const periodEnd = iso(match.next_payment_date) ?? monthLater(now);
          await adminRest("rpc/gasto_radar_apply_mp_event", "POST", {
            p_event_id: `reconcile:${subscriptionId}`,
            p_event_type: "subscription_preapproval",
            p_resource_id: subscriptionId,
            p_user_id: user.id,
            p_subscription_id: subscriptionId,
            p_external_reference: reference,
            p_status: "active",
            p_payment_status: "approved",
            p_payment_id: null,
            p_payment_at: now,
            p_period_start: now,
            p_period_end: periodEnd,
          });
          // Refresh the row from the DB after applying the event.
          const refreshed = await adminRest(`gasto_radar_entitlements?select=${encodeURIComponent(select)}&user_id=eq.${encodeURIComponent(user.id)}&limit=1`);
          row = Array.isArray(refreshed) ? refreshed[0] : row;
        }
        // Se ainda não houver pagamento aprovado, mantém o usuário em Free/Pending.
        // A reconciliação pode ser executada novamente quando o pagamento vier.
      }
    }

    const end = row?.current_period_end ?? null;
    const paidPeriodValid = !!end && Date.parse(end) > Date.now();
    const status = row?.status ?? "inactive";
    const statusAllowsAccess = ["active", "past_due", "canceled", "paused", "pending"].includes(status);
    // in_mediation is an open dispute, not a confirmed reversal. Keep access
    // during the already-paid period; only a confirmed full refund or adverse
    // chargeback written by the verified webhook revokes it.
    const revokedPayment = ["refunded", "charged_back"].includes(String(row?.last_payment_status ?? "").toLowerCase());
    const hasAccess = row?.plan === "pro" && paidPeriodValid && statusAllowsAccess && !revokedPayment;
    const displayedStatus = !!end && !paidPeriodValid && statusAllowsAccess ? "expired" : status;
    return json({
      plan: hasAccess ? "pro" : "free",
      status: displayedStatus,
      current_period_end: end,
      has_access: hasAccess,
      last_payment_status: row?.last_payment_status ?? null,
    });
  } catch {
    return json({ error: "entitlement_unavailable" }, 502);
  }
});