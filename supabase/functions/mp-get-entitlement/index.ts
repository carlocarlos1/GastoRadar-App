import { adminRest, authenticatedUser, json } from "../_shared/common.ts";

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  let user: { id: string; email: string };
  try { user = await authenticatedUser(req); }
  catch { return json({ error: "unauthorized" }, 401); }
  try {
    const rows = await adminRest(`gasto_radar_entitlements?select=plan,status,current_period_end,last_payment_status&user_id=eq.${encodeURIComponent(user.id)}&limit=1`);
    const row = Array.isArray(rows) ? rows[0] : null;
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
