import { adminRest, authenticatedUser, json, mercadoPago } from "../_shared/common.ts";

function text(value: unknown): string {
  return typeof value === "string" || typeof value === "number" ? String(value) : "";
}

function matchesPlan(recurring: any): boolean {
  return Number(recurring?.transaction_amount) === 9
    && recurring?.currency_id === "BRL"
    && Number(recurring?.frequency) === 1
    && recurring?.frequency_type === "months"
    && recurring?.free_trial == null;
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  let user: { id: string; email: string };
  try { user = await authenticatedUser(req); }
  catch { return json({ error: "unauthorized" }, 401); }

  try {
    const rows = await adminRest(`gasto_radar_entitlements?select=plan,status,provider,provider_subscription_id,provider_external_reference,current_period_end,last_payment_status&user_id=eq.${encodeURIComponent(user.id)}&limit=1`);
    const entitlement = Array.isArray(rows) ? rows[0] : null;
    if (!entitlement || entitlement.provider !== "mercadopago" || !entitlement.provider_subscription_id
      || !entitlement.provider_external_reference) {
      return json({ error: "subscription_not_found" }, 404);
    }

    const subId = text(entitlement.provider_subscription_id);
    const reference = text(entitlement.provider_external_reference);
    const seller = await mercadoPago("/users/me");
    const sellerId = text(seller?.id);
    if (!/^\d+$/.test(sellerId)) throw new Error("MERCADOPAGO_SELLER_ID_UNAVAILABLE");

    const current = await mercadoPago(`/preapproval/${encodeURIComponent(subId)}`);
    const validSubscription = text(current?.id) === subId
      && text(current?.collector_id) === sellerId
      && text(current?.external_reference) === reference
      && matchesPlan(current?.auto_recurring);
    if (!validSubscription) return json({ error: "subscription_not_owned_or_plan_mismatch" }, 409);

    let canceled = current;
    if (! ["cancelled", "canceled"].includes(text(current?.status).toLowerCase())) {
      canceled = await mercadoPago(`/preapproval/${encodeURIComponent(subId)}`, "PUT", { status: "cancelled" });
    }
    if (text(canceled?.id) !== subId
      || text(canceled?.collector_id) !== sellerId
      || text(canceled?.external_reference) !== reference
      || !["cancelled", "canceled"].includes(text(canceled?.status).toLowerCase())
      || !matchesPlan(canceled?.auto_recurring)) {
      return json({ error: "cancellation_not_confirmed" }, 502);
    }

    // Change only recurrence state. The database's paid period and plan are
    // owned by the webhook RPC; writing a plan computed from this earlier read
    // could race a concurrently confirmed renewal and revoke paid access.
    const updated = await adminRest(
      `gasto_radar_entitlements?user_id=eq.${encodeURIComponent(user.id)}&provider=eq.mercadopago&provider_subscription_id=eq.${encodeURIComponent(subId)}&provider_external_reference=eq.${encodeURIComponent(reference)}`,
      "PATCH",
      { status: "canceled", provider_authorization_url: null },
      "return=representation",
    );
    if (!Array.isArray(updated) || updated.length !== 1) {
      return json({ error: "entitlement_update_not_confirmed" }, 503);
    }

    const latest = updated[0];
    const periodEnd = Date.parse(text(latest?.current_period_end));
    const revoked = ["refunded", "charged_back"].includes(text(latest?.last_payment_status).toLowerCase());
    const accessUntil = Number.isFinite(periodEnd) && periodEnd > Date.now() && !revoked
      ? text(latest.current_period_end)
      : null;
    return json({ status: "canceled", access_until: accessUntil });
  } catch (error) {
    console.error("mp-cancel-subscription failed", error instanceof Error ? error.message.split(":")[0] : "unknown");
    return json({ error: "cancellation_failed", message: "Não foi possível confirmar o cancelamento com o Mercado Pago." }, 502);
  }
});
