import { adminRest, authenticatedUser, json, mercadoPago, mercadoPagoEnvironment, SUPABASE_URL } from "../_shared/common.ts";

function checkoutUrl(value: unknown): string {
  if (typeof value !== "string") throw new Error("Mercado Pago did not return a checkout URL");
  const parsed = new URL(value);
  const host = parsed.hostname.toLowerCase();
  const mercadoPagoHost = ["mercadopago.com.br", "mercadopago.com"].some((domain) => host === domain || host.endsWith(`.${domain}`));
  if (parsed.protocol !== "https:" || !mercadoPagoHost) {
    throw new Error("Mercado Pago returned an invalid checkout URL");
  }
  return parsed.toString();
}

function matchesPlan(recurring: any): boolean {
  return Number(recurring?.transaction_amount) === 9
    && recurring?.currency_id === "BRL"
    && Number(recurring?.frequency) === 1
    && recurring?.frequency_type === "months"
    && recurring?.free_trial == null;
}

function sellerId(value: unknown): string {
  const id = typeof value === "string" || typeof value === "number" ? String(value) : "";
  if (!/^\d+$/.test(id)) throw new Error("Mercado Pago seller could not be verified");
  return id;
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  let user: { id: string; email: string };
  try { user = await authenticatedUser(req); }
  catch { return json({ error: "unauthorized", message: "Entre na sua conta para assinar o Pro." }, 401); }

  try {
    const environment = mercadoPagoEnvironment();
    if (!Deno.env.get("MERCADOPAGO_ACCESS_TOKEN")) throw new Error("MERCADOPAGO_ACCESS_TOKEN is not configured");
    const expectedSellerId = sellerId((await mercadoPago("/users/me"))?.id);

    // An expired paid period must not remain stuck as plan=pro in the row.
    // The reserve RPC only replaces free entitlements, so normalize it first.
    const now = new Date().toISOString();
    await adminRest(`gasto_radar_entitlements?user_id=eq.${encodeURIComponent(user.id)}&plan=eq.pro&current_period_end=lte.${encodeURIComponent(now)}`, "PATCH", {
      plan: "free",
      status: "expired",
      provider_authorization_url: null,
    }, "return=minimal");

    const existingRows = await adminRest(`gasto_radar_entitlements?select=plan,status,provider_subscription_id,provider_external_reference,provider_authorization_url,current_period_end,last_payment_status&user_id=eq.${encodeURIComponent(user.id)}&limit=1`);
    const existing = Array.isArray(existingRows) ? existingRows[0] : null;
    const revokedPayment = ["refunded", "charged_back"].includes(String(existing?.last_payment_status ?? "").toLowerCase());
    if (existing?.plan === "pro" && !revokedPayment && existing.current_period_end && Date.parse(existing.current_period_end) > Date.now()) {
      return json({ already_active: true, status: existing.status });
    }
    if (existing?.plan === "pro" && revokedPayment) {
      await adminRest(`gasto_radar_entitlements?user_id=eq.${encodeURIComponent(user.id)}&plan=eq.pro&last_payment_status=eq.${encodeURIComponent(String(existing.last_payment_status))}`, "PATCH", {
        plan: "free",
        status: "past_due",
        provider_authorization_url: null,
      }, "return=minimal");
    }
    if (existing?.status === "pending" && existing.provider_subscription_id && existing.provider_authorization_url) {
      const current = await mercadoPago(`/preapproval/${encodeURIComponent(String(existing.provider_subscription_id))}`);
      if (String(current?.id) !== String(existing.provider_subscription_id)
        || String(current?.external_reference ?? "") !== String(existing.provider_external_reference ?? "")
        || sellerId(current?.collector_id) !== expectedSellerId
        || !matchesPlan(current?.auto_recurring)) {
        throw new Error("Pending subscription no longer matches the reserved checkout");
      }
      if (["pending", "authorized"].includes(String(current.status))) {
        return json({ already_active: false, status: "pending", authorization_url: checkoutUrl(existing.provider_authorization_url) });
      }
      if (!["canceled", "cancelled", "paused"].includes(String(current.status))) {
        return json({ error: "checkout_in_progress", message: "Já estamos verificando sua assinatura. Tente novamente em instantes." }, 409);
      }
      await adminRest(`gasto_radar_entitlements?user_id=eq.${encodeURIComponent(user.id)}&provider=eq.mercadopago&provider_subscription_id=eq.${encodeURIComponent(String(existing.provider_subscription_id))}&provider_external_reference=eq.${encodeURIComponent(String(existing.provider_external_reference))}`, "PATCH", {
        plan: "free",
        status: "canceled",
        provider_authorization_url: null,
      }, "return=minimal");
    }

    const proposedReference = `gasto-radar-pro:${user.id}:${crypto.randomUUID()}`;
    const reservation = await adminRest("rpc/gasto_radar_reserve_mp_subscription", "POST", {
      p_user_id: user.id,
      p_external_reference: proposedReference,
    });
    if (reservation.plan === "pro" && reservation.current_period_end && Date.parse(reservation.current_period_end) > Date.now()) {
      return json({ already_active: true, status: reservation.status });
    }

    const reference = String(reservation.external_reference ?? "");
    if (!reference || !reference.startsWith(`gasto-radar-pro:${user.id}:`)) throw new Error("Unable to reserve subscription");
    if (reference !== proposedReference) {
      if (reservation.provider_subscription_id && reservation.authorization_url) {
        const current = await mercadoPago(`/preapproval/${encodeURIComponent(String(reservation.provider_subscription_id))}`);
        if (String(current?.id) !== String(reservation.provider_subscription_id)
          || String(current?.external_reference ?? "") !== reference
          || sellerId(current?.collector_id) !== expectedSellerId
          || !matchesPlan(current?.auto_recurring)) {
          throw new Error("Reserved subscription no longer matches the checkout");
        }
        if (!["pending", "authorized"].includes(String(current.status))) {
          return json({ error: "checkout_in_progress", message: "Já estamos verificando sua assinatura. Tente novamente em instantes." }, 409);
        }
        return json({ already_active: false, status: "pending", authorization_url: checkoutUrl(reservation.authorization_url) });
      }
      const found = await mercadoPago(`/preapproval/search?external_reference=${encodeURIComponent(reference)}`);
      const item = Array.isArray(found?.results) ? found.results[0] : null;
      const recurring = item?.auto_recurring;
      const rawCheckoutUrl = environment === "test" ? (item?.sandbox_init_point ?? item?.init_point) : item?.init_point;
      if (item?.id && rawCheckoutUrl && item?.external_reference === reference
        && sellerId(item?.collector_id) === expectedSellerId && matchesPlan(recurring)) {
        const href = checkoutUrl(rawCheckoutUrl);
        await adminRest("gasto_radar_entitlements?on_conflict=user_id", "POST", {
          user_id: user.id, plan: "free", status: "pending", provider: "mercadopago",
          provider_external_reference: reference, provider_subscription_id: String(item.id),
          provider_authorization_url: href,
        }, "resolution=merge-duplicates,return=minimal");
        return json({ status: "pending", authorization_url: href });
      }
      return json({ error: "checkout_in_progress", message: "Já estamos preparando seu checkout. Aguarde alguns instantes e tente novamente." }, 409);
    }

    const idempotencyKey = reference.split(":").at(-1)!;
    const created = await mercadoPago("/preapproval", "POST", {
      reason: "Gasto Radar Pro · assinatura mensal",
      external_reference: reference,
      payer_email: user.email,
      status: "pending",
      auto_recurring: { frequency: 1, frequency_type: "months", transaction_amount: 9, currency_id: "BRL" },
      back_url: `${SUPABASE_URL}/functions/v1/mp-return`,
    }, idempotencyKey);
    if (!created?.id || !created?.init_point || String(created?.status ?? "").toLowerCase() !== "pending"
      || String(created?.external_reference ?? "") !== reference
      || sellerId(created?.collector_id) !== expectedSellerId
      || !matchesPlan(created?.auto_recurring)) {
      throw new Error("Mercado Pago returned a subscription that does not match the configured plan");
    }
    const rawAuthorizationUrl = environment === "test" ? (created.sandbox_init_point ?? created.init_point) : created.init_point;
    const authorizationUrl = checkoutUrl(rawAuthorizationUrl);
    await adminRest("gasto_radar_entitlements?on_conflict=user_id", "POST", {
      user_id: user.id,
      plan: "free",
      status: "pending",
      provider: "mercadopago",
      provider_external_reference: reference,
      provider_subscription_id: String(created.id),
      provider_authorization_url: authorizationUrl,
      current_period_start: null,
      current_period_end: null,
      last_payment_id: null,
      last_payment_at: null,
      last_payment_status: null,
    }, "resolution=merge-duplicates,return=minimal");
    return json({ status: "pending", authorization_url: authorizationUrl });
  } catch (error) {
    // Avoid logging provider responses or credentials. The caller receives a generic failure.
    console.error("mp-create-subscription failed", error instanceof Error ? error.message.split(":")[0] : "unknown");
    return json({ error: "subscription_creation_failed", message: "Não foi possível preparar a assinatura recorrente. Tente novamente." }, 502);
  }
});
