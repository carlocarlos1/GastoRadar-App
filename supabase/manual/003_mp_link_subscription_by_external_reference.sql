-- Gasto Radar: corrective replacement for the MP event RPC that allows
-- linking a reserved entitlement row (provider_subscription_id IS NULL) to a
-- verified Mercado Pago subscription by its external reference.
--
-- Supersedes 002_mp_event_in_mediation_preserves_paid_period.sql and the
-- original mercadopago_entitlement_period_guard.sql. Run manually in the
-- Supabase SQL Editor before publishing the updated Edge Functions.
--
-- Behavior changes vs the original RPC:
--   1. in_mediation no longer revokes access immediately (preserves the
--      already-paid period). Only a confirmed full refund (refunded) or an
--      adverse chargeback (charged_back) revokes now.
--   2. The UPDATE now matches rows whose provider_subscription_id is still
--      NULL (a reserved row that the create function failed to link), as long
--      as the external reference and user match. This lets the verified
--      webhook (and the reconciliation path in mp-get-entitlement) attach the
--      real Mercado Pago subscription id and grant Pro.
--
-- Security: the RPC remains service_role-only (revoked from public/anon/
-- authenticated). The external reference embeds the user UUID and is
-- server-generated, so matching on it does not let one user claim another's
-- subscription.

create or replace function public.gasto_radar_apply_mp_event(
    p_event_id text,
    p_event_type text,
    p_resource_id text,
    p_user_id uuid,
    p_subscription_id text,
    p_external_reference text,
    p_status text,
    p_payment_status text,
    p_payment_id text,
    p_payment_at timestamptz,
    p_period_start timestamptz,
    p_period_end timestamptz
)
returns boolean
language plpgsql
security definer
set search_path = pg_catalog, public
as $function$
declare
    inserted_event text;
    existing_event_type text;
    existing_resource_id text;
    changed_rows integer;
begin
    if p_event_id is null or length(p_event_id) = 0 or length(p_event_id) > 200
       or p_status not in ('pending', 'active', 'past_due', 'paused', 'canceled') then
        raise exception 'invalid Mercado Pago event';
    end if;

    insert into public.gasto_radar_mp_webhook_events(event_id, event_type, resource_id)
    values (p_event_id, p_event_type, p_resource_id)
    on conflict (event_id) do nothing
    returning event_id into inserted_event;
    if inserted_event is null then
        select event_type, resource_id
          into existing_event_type, existing_resource_id
          from public.gasto_radar_mp_webhook_events
         where event_id = p_event_id;
        if existing_event_type = p_event_type and existing_resource_id = p_resource_id then
            return false;
        end if;
        raise exception 'Mercado Pago event id collision';
    end if;

    update public.gasto_radar_entitlements as e
       set status = p_status,
           plan = case
               when lower(coalesce(p_payment_status, '')) in ('refunded', 'charged_back')
                   then 'free'
               when lower(coalesce(p_payment_status, '')) = 'approved'
                   and p_status in ('active', 'paused', 'canceled', 'past_due')
                   and p_period_end is not null and p_period_end > pg_catalog.now()
                   then 'pro'
               when e.plan = 'pro'
                   and e.current_period_end > pg_catalog.now()
                   and p_status in ('pending', 'active', 'past_due', 'paused', 'canceled')
                   then 'pro'
               else 'free'
           end,
           provider = 'mercadopago',
           provider_subscription_id = p_subscription_id,
           provider_external_reference = p_external_reference,
           current_period_start = case when lower(coalesce(p_payment_status, '')) = 'approved'
               then coalesce(p_period_start, e.current_period_start) else e.current_period_start end,
           current_period_end = case when lower(coalesce(p_payment_status, '')) = 'approved'
               then p_period_end else e.current_period_end end,
           last_payment_id = case when lower(coalesce(p_payment_status, '')) = 'approved'
               then coalesce(p_payment_id, e.last_payment_id) else e.last_payment_id end,
           last_payment_at = case when lower(coalesce(p_payment_status, '')) = 'approved'
               then coalesce(p_payment_at, e.last_payment_at) else e.last_payment_at end,
           last_payment_status = coalesce(p_payment_status, e.last_payment_status),
           updated_at = pg_catalog.clock_timestamp()
     where e.user_id = p_user_id
       and e.provider = 'mercadopago'
       and e.provider_external_reference = p_external_reference
       and (e.provider_subscription_id = p_subscription_id or e.provider_subscription_id is null);

    get diagnostics changed_rows = row_count;
    if changed_rows <> 1 then
        raise exception 'subscription does not match an entitlement';
    end if;
    return true;
end;
$function$;

revoke all on function public.gasto_radar_apply_mp_event(
    text, text, text, uuid, text, text, text, text, text, timestamptz, timestamptz, timestamptz
) from public, anon, authenticated;
grant execute on function public.gasto_radar_apply_mp_event(
    text, text, text, uuid, text, text, text, text, text, timestamptz, timestamptz, timestamptz
) to service_role;
