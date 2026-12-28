-- Mercado Pago recurring subscriptions. Apply after schema.sql.
-- Client roles intentionally receive no entitlement or event-table access.

alter table public.gasto_radar_entitlements
    drop constraint if exists gasto_radar_entitlements_status_check;
alter table public.gasto_radar_entitlements
    add constraint gasto_radar_entitlements_status_check
    check (status in ('inactive', 'pending', 'active', 'past_due', 'paused', 'canceled', 'expired'));

alter table public.gasto_radar_entitlements
    add column if not exists provider_external_reference text,
    add column if not exists provider_authorization_url text,
    add column if not exists current_period_start timestamptz,
    add column if not exists last_payment_id text,
    add column if not exists last_payment_at timestamptz,
    add column if not exists last_payment_status text;

create index if not exists gasto_radar_entitlements_mp_subscription_idx
    on public.gasto_radar_entitlements (provider_subscription_id)
    where provider_subscription_id is not null;
create unique index if not exists gasto_radar_entitlements_mp_reference_idx
    on public.gasto_radar_entitlements (provider_external_reference)
    where provider_external_reference is not null;

create table if not exists public.gasto_radar_mp_webhook_events (
    event_id text primary key,
    event_type text not null,
    resource_id text not null,
    received_at timestamptz not null default now(),
    processed_at timestamptz not null default now()
);
alter table public.gasto_radar_mp_webhook_events enable row level security;
revoke all on table public.gasto_radar_mp_webhook_events from public, anon, authenticated, service_role;
grant select, insert, update on table public.gasto_radar_mp_webhook_events to service_role;

create or replace function gasto_radar_private.gasto_radar_entitlement_updated_at()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $function$
begin
    new.updated_at := pg_catalog.clock_timestamp();
    return new;
end;
$function$;
revoke all on function gasto_radar_private.gasto_radar_entitlement_updated_at()
    from public, anon, authenticated, service_role;
drop trigger if exists gasto_radar_entitlement_updated_at
    on public.gasto_radar_entitlements;
create trigger gasto_radar_entitlement_updated_at
    before update on public.gasto_radar_entitlements
    for each row execute function gasto_radar_private.gasto_radar_entitlement_updated_at();

revoke all on table public.gasto_radar_entitlements from public, anon, authenticated, service_role;
grant select, insert, update on table public.gasto_radar_entitlements to service_role;

-- This SECURITY DEFINER transaction is callable only by service_role. It
-- records a notification and changes the entitlement atomically; a missing
-- matching subscription raises and rolls back the event record so MP retries.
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
    entitlement public.gasto_radar_entitlements%rowtype;
    normalized_status text;
    normalized_payment_status text;
begin
    if p_event_id is null or pg_catalog.btrim(p_event_id) = '' or pg_catalog.length(p_event_id) > 200
       or p_event_type is null or pg_catalog.btrim(p_event_type) = '' or pg_catalog.length(p_event_type) > 100
       or p_resource_id is null or pg_catalog.btrim(p_resource_id) = '' or pg_catalog.length(p_resource_id) > 200
       or p_user_id is null
       or p_subscription_id is null or pg_catalog.btrim(p_subscription_id) = '' or pg_catalog.length(p_subscription_id) > 200
       or p_external_reference is null or pg_catalog.btrim(p_external_reference) = '' or pg_catalog.length(p_external_reference) > 500
       or p_status is null
       or pg_catalog.lower(pg_catalog.btrim(p_status)) not in (
           'inactive', 'pending', 'active', 'past_due', 'paused', 'canceled', 'expired'
       ) then
        raise exception 'invalid Mercado Pago event';
    end if;

    normalized_status := pg_catalog.lower(pg_catalog.btrim(p_status));
    if p_event_type not in (
        'subscription_preapproval', 'subscription_authorized_payment', 'payment',
        'topic_chargebacks_wh', 'chargebacks', 'topic_claims_integration_wh', 'claim'
    ) then
        raise exception 'unsupported Mercado Pago event type';
    end if;
    normalized_payment_status := case
        when p_payment_status is null then null
        else pg_catalog.lower(pg_catalog.btrim(p_payment_status))
    end;

    if p_payment_status is not null and (
        normalized_payment_status = '' or normalized_payment_status not in (
            'approved', 'pending', 'in_process', 'authorized', 'rejected',
            'cancelled', 'canceled', 'refunded', 'charged_back', 'in_mediation'
        )
    ) then
        raise exception 'invalid Mercado Pago payment status';
    end if;

    if normalized_payment_status is not null and (
        p_payment_id is null or pg_catalog.btrim(p_payment_id) = '' or pg_catalog.length(p_payment_id) > 100 or p_payment_at is null
    ) then
        raise exception 'payment id and timestamp are required';
    end if;
    if normalized_payment_status is null and (
        p_payment_id is not null or p_payment_at is not null
        or p_period_start is not null or p_period_end is not null
    ) then
        raise exception 'payment fields require a payment status';
    end if;
    if normalized_payment_status = 'approved' and (
        p_period_start is null or p_period_end is null
        or p_period_end <= p_period_start
        or p_period_start <> p_payment_at
        or p_period_end <= p_payment_at
        or p_period_end > p_payment_at + interval '32 days'
    ) then
        raise exception 'approved payment requires a valid billing period';
    end if;
    if normalized_payment_status is not null and normalized_payment_status <> 'approved'
       and (p_period_start is not null or p_period_end is not null) then
        raise exception 'billing period is only valid for an approved payment';
    end if;

    -- Lock the exact entitlement before recording the event. This serializes
    -- distinct webhook deliveries for one subscription and rolls back the
    -- event insert if its subscription/user/reference tuple does not match.
    select *
      into entitlement
      from public.gasto_radar_entitlements as e
     where e.user_id = p_user_id
       and e.provider = 'mercadopago'
       and e.provider_external_reference = p_external_reference
       and e.provider_subscription_id = p_subscription_id
     for update;

    if not found then
        raise exception 'subscription does not match an entitlement';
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

    -- A dispute under review is not a payment reversal. Do not write
    -- in_mediation into last_payment_status: the existing entitlement reader
    -- treats that field as revoked, while the paid period must remain usable.
    if normalized_payment_status = 'in_mediation' then
        -- Repair rows previously marked in_mediation by an older webhook
        -- implementation, but only for their same still-paid payment.
        if p_payment_id = entitlement.last_payment_id
           and entitlement.last_payment_status = 'in_mediation'
           and entitlement.current_period_end > pg_catalog.now() then
            update public.gasto_radar_entitlements as e
               set plan = 'pro',
                   status = case
                       when e.status = 'canceled' then 'canceled'
                       when normalized_status = 'pending' then 'active'
                       else normalized_status
                   end,
                   last_payment_status = 'approved',
                   updated_at = pg_catalog.clock_timestamp()
             where e.user_id = p_user_id
               and e.provider = 'mercadopago'
               and e.provider_external_reference = p_external_reference
               and e.provider_subscription_id = p_subscription_id;
            return true;
        end if;
        return true;
    end if;

    -- A confirmed full refund or resolved adverse chargeback revokes only the
    -- payment that currently backs this entitlement. Older payments cannot
    -- revoke a later renewal.
    if normalized_payment_status in ('refunded', 'charged_back') then
        if p_payment_id is distinct from entitlement.last_payment_id then
            return false;
        end if;

        update public.gasto_radar_entitlements as e
           set plan = 'free',
               status = case when e.status = 'canceled' then 'canceled' else normalized_status end,
               last_payment_status = normalized_payment_status,
               updated_at = pg_catalog.clock_timestamp()
         where e.user_id = p_user_id
           and e.provider = 'mercadopago'
           and e.provider_external_reference = p_external_reference
           and e.provider_subscription_id = p_subscription_id;
        return true;
    end if;

    if normalized_payment_status is not null then
        -- The same payment may not renew twice. If an authoritative chargeback
        -- lookup later says coverage was applied, restore only its still-valid
        -- original period; never extend it again. A refund is never restored.
        if p_payment_id = entitlement.last_payment_id then
            if normalized_payment_status = 'approved'
               and entitlement.last_payment_status in ('in_mediation', 'charged_back')
               and entitlement.current_period_end > pg_catalog.now() then
                update public.gasto_radar_entitlements as e
                   set plan = 'pro',
                       status = case
                           when e.status = 'canceled' then 'canceled'
                           when normalized_status = 'pending' then 'active'
                           else normalized_status
                       end,
                       last_payment_status = 'approved',
                       updated_at = pg_catalog.clock_timestamp()
                 where e.user_id = p_user_id
                   and e.provider = 'mercadopago'
                   and e.provider_external_reference = p_external_reference
                   and e.provider_subscription_id = p_subscription_id;
                return true;
            end if;
            return false;
        end if;

        -- Ignore older/equal provider timestamps, including late pending or
        -- rejected retries, so they cannot replace a newer approved payment.
        if entitlement.last_payment_at is not null and p_payment_at <= entitlement.last_payment_at then
            return false;
        end if;
    end if;

    update public.gasto_radar_entitlements as e
       set status = case
               -- Cancellation is terminal for this external reference. A
               -- concurrent/stale subscription notification cannot reactivate
               -- the canceled recurrence; a verified late payment may still
               -- grant only its own paid period below.
               when e.status = 'canceled' then 'canceled'
               when normalized_status = 'pending'
                    and (normalized_payment_status = 'approved'
                         or (e.plan = 'pro' and e.current_period_end > pg_catalog.now()))
                   then 'active'
               else normalized_status
           end,
           plan = case
               when normalized_payment_status = 'approved' and p_period_end > pg_catalog.now() then 'pro'
               when e.plan = 'pro' and e.current_period_end > pg_catalog.now() then 'pro'
               else 'free'
           end,
           provider = 'mercadopago',
           provider_subscription_id = p_subscription_id,
           provider_external_reference = p_external_reference,
           current_period_start = case
               when normalized_payment_status = 'approved'
                    and (e.current_period_end is null or p_period_end >= e.current_period_end)
                   then p_period_start
               else e.current_period_start
           end,
           current_period_end = case
               when normalized_payment_status = 'approved' then
                   case when e.current_period_end > p_period_end then e.current_period_end else p_period_end end
               else e.current_period_end
           end,
           last_payment_id = case when normalized_payment_status = 'approved' then p_payment_id else e.last_payment_id end,
           last_payment_at = case when normalized_payment_status = 'approved' then p_payment_at else e.last_payment_at end,
           last_payment_status = case
               -- Only an approved charge becomes the latest payment marker.
               -- Pending/rejected retries cannot overwrite it.
               when normalized_payment_status = 'approved' then 'approved'
               else e.last_payment_status
           end,
           updated_at = pg_catalog.clock_timestamp()
     where e.user_id = p_user_id
       and e.provider = 'mercadopago'
       and e.provider_external_reference = p_external_reference
       and e.provider_subscription_id = p_subscription_id;

    return true;
end;
$function$;

revoke all on function public.gasto_radar_apply_mp_event(
    text, text, text, uuid, text, text, text, text, text, timestamptz, timestamptz, timestamptz
) from public, anon, authenticated;
grant execute on function public.gasto_radar_apply_mp_event(
    text, text, text, uuid, text, text, text, text, text, timestamptz, timestamptz, timestamptz
) to service_role;

-- Atomically reserve a single in-flight checkout per account. Concurrent taps
-- receive the already reserved reference instead of creating parallel plans.
create or replace function public.gasto_radar_reserve_mp_subscription(
    p_user_id uuid,
    p_external_reference text
)
returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $function$
declare
    result public.gasto_radar_entitlements%rowtype;
begin
    insert into public.gasto_radar_entitlements(
        user_id, plan, status, provider, provider_external_reference, updated_at
    ) values (
        p_user_id, 'free', 'pending', 'mercadopago', p_external_reference, pg_catalog.clock_timestamp()
    )
    on conflict (user_id) do update
       set plan = 'free', status = 'pending', provider = 'mercadopago',
           provider_external_reference = excluded.provider_external_reference,
           provider_subscription_id = null, provider_authorization_url = null,
           updated_at = pg_catalog.clock_timestamp()
     where public.gasto_radar_entitlements.plan = 'free'
       and (public.gasto_radar_entitlements.status in ('inactive', 'past_due', 'paused', 'canceled', 'expired')
            or (public.gasto_radar_entitlements.status = 'pending'
                and public.gasto_radar_entitlements.updated_at < pg_catalog.now() - interval '5 minutes'))
       and (public.gasto_radar_entitlements.current_period_end is null
            or public.gasto_radar_entitlements.current_period_end <= pg_catalog.now()
            or public.gasto_radar_entitlements.last_payment_status in ('refunded', 'charged_back'))
    returning * into result;

    if not found then
        select * into result from public.gasto_radar_entitlements where user_id = p_user_id;
    end if;
    if result.user_id is null then raise exception 'unable to reserve subscription'; end if;
    return pg_catalog.jsonb_build_object(
        'external_reference', result.provider_external_reference,
        'provider_subscription_id', result.provider_subscription_id,
        'authorization_url', result.provider_authorization_url,
        'status', result.status,
        'plan', result.plan,
        'current_period_end', result.current_period_end
    );
end;
$function$;
revoke all on function public.gasto_radar_reserve_mp_subscription(uuid, text)
    from public, anon, authenticated;
grant execute on function public.gasto_radar_reserve_mp_subscription(uuid, text) to service_role;
