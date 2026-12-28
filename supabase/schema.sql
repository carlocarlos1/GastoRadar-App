-- Gasto Radar: optional account sync schema for Supabase Free.
-- Review this file before running it in Supabase Dashboard > SQL Editor.
-- Apply the versioned Mercado Pago migration after this base schema before
-- deploying the corresponding Edge Functions.

create table if not exists public.gasto_radar_user_data (
    user_id uuid primary key references auth.users(id) on delete cascade,
    payload jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now()
);

create table if not exists public.gasto_radar_deleted_records (
    user_id uuid not null references auth.users(id) on delete cascade,
    entity text not null check (entity in (
        'subs', 'radar', 'opportunities', 'snapshots', 'expense_events',
        'calendar_payments', 'alternatives', 'assistant_history', 'dismissed_waste'
    )),
    record_id text not null check (length(record_id) between 1 and 512),
    deleted_at timestamptz not null default now(),
    primary key (user_id, entity, record_id)
);

-- This table is reserved for a trusted future payment backend. Client roles
-- receive no permissions and no RLS policies. Never put service_role in an APK.
create table if not exists public.gasto_radar_entitlements (
    user_id uuid primary key references auth.users(id) on delete cascade,
    plan text not null default 'free' check (plan in ('free', 'pro')),
    status text not null default 'inactive' check (status in ('inactive', 'pending', 'active', 'past_due', 'canceled', 'expired')),
    provider text,
    provider_subscription_id text,
    current_period_end timestamptz,
    updated_at timestamptz not null default now()
);

-- Reset policies on these tables so an old permissive policy cannot survive
-- a re-run and combine with the restrictive policies below.
do $schema$
declare
    p record;
begin
    for p in
        select schemaname, tablename, policyname
        from pg_catalog.pg_policies
        where schemaname = 'public'
          and tablename in (
              'gasto_radar_user_data',
              'gasto_radar_deleted_records',
              'gasto_radar_entitlements'
          )
    loop
        execute pg_catalog.format(
            'drop policy %I on %I.%I', p.policyname, p.schemaname, p.tablename
        );
    end loop;
end
$schema$;

alter table public.gasto_radar_user_data enable row level security;
alter table public.gasto_radar_deleted_records enable row level security;
alter table public.gasto_radar_entitlements enable row level security;

-- Remove inherited/default access explicitly, then grant only what each role needs.
revoke all on table public.gasto_radar_user_data
    from public, anon, authenticated, service_role;
revoke all on table public.gasto_radar_deleted_records
    from public, anon, authenticated, service_role;
revoke all on table public.gasto_radar_entitlements
    from public, anon, authenticated, service_role;

grant select, insert, update on table public.gasto_radar_user_data to authenticated;
grant select, insert on table public.gasto_radar_deleted_records to authenticated;
-- Only a trusted server using its protected service_role credential may manage
-- entitlements. Do not expose this credential in the Android application.
grant select, insert, update on table public.gasto_radar_entitlements to service_role;

create policy "Users read their own Gasto Radar data"
    on public.gasto_radar_user_data for select to authenticated
    using ((select auth.uid()) = user_id);

create policy "Users insert their own Gasto Radar data"
    on public.gasto_radar_user_data for insert to authenticated
    with check ((select auth.uid()) = user_id);

create policy "Users update their own Gasto Radar data"
    on public.gasto_radar_user_data for update to authenticated
    using ((select auth.uid()) = user_id)
    with check ((select auth.uid()) = user_id);

create policy "Users read their own Gasto Radar deletion markers"
    on public.gasto_radar_deleted_records for select to authenticated
    using ((select auth.uid()) = user_id);

create policy "Users add their own Gasto Radar deletion markers"
    on public.gasto_radar_deleted_records for insert to authenticated
    with check ((select auth.uid()) = user_id);

-- No client policies are created for gasto_radar_entitlements.

-- Tombstones preserve deletions across future whole-document JSON syncs.
-- Stable keys follow the current LocalCloudData.merge() conventions.
create schema if not exists gasto_radar_private;
revoke all on schema gasto_radar_private from public, anon, authenticated, service_role;

create or replace function gasto_radar_private.gasto_radar_sync_user_data_before_write()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $function$
declare
    collection text;
    filtered jsonb;
    deleted_snapshot_keys text[];
begin
    -- The app may send updated_at, but this server-side value always wins.
    new.updated_at := pg_catalog.clock_timestamp();

    if new.payload is null
       or pg_catalog.jsonb_typeof(new.payload) <> 'object'
       or pg_catalog.jsonb_typeof(new.payload -> 'data') <> 'object' then
        return new;
    end if;

    foreach collection in array array[
        'subs', 'radar', 'opportunities', 'expense_events', 'calendar_payments',
        'alternatives', 'assistant_history', 'dismissed_waste'
    ] loop
        if pg_catalog.jsonb_typeof(new.payload -> 'data' -> collection) = 'array' then
            select coalesce(
                       pg_catalog.jsonb_agg(item.value order by item.ordinality),
                       '[]'::jsonb
                   )
              into filtered
              from pg_catalog.jsonb_array_elements(new.payload -> 'data' -> collection)
                   with ordinality as item(value, ordinality)
             where not exists (
                 select 1
                   from public.gasto_radar_deleted_records as deleted
                  where deleted.user_id = new.user_id
                    and deleted.entity = collection
                    and deleted.record_id = case collection
                        when 'subs' then item.value ->> 'id'
                        when 'alternatives' then item.value ->> 'id'
                        when 'calendar_payments' then coalesce(
                            nullif(item.value ->> 'chargeId', ''),
                            (item.value ->> 'subId') || '@' || (item.value ->> 'date')
                        )
                        when 'expense_events' then
                            (item.value ->> 'type') || '|' ||
                            (item.value ->> 'name') || '|' ||
                            (item.value ->> 'date')
                        when 'opportunities' then
                            (item.value ->> 'subId') || '|' ||
                            (item.value ->> 'name') || '|' ||
                            (item.value ->> 'date')
                        when 'assistant_history' then
                            (item.value ->> 'role') || '|' ||
                            (item.value ->> 'text') || '|' ||
                            (item.value ->> 'date')
                        when 'radar' then case
                            when pg_catalog.jsonb_typeof(item.value) = 'string'
                            then item.value #>> '{}'
                            else null
                        end
                        when 'dismissed_waste' then case
                            when pg_catalog.jsonb_typeof(item.value) = 'string'
                            then item.value #>> '{}'
                            else null
                        end
                        else null
                    end
             );
            new.payload := pg_catalog.jsonb_set(
                new.payload, array['data', collection], filtered, true
            );
        end if;
    end loop;

    -- Snapshots are stored as an object keyed by month, not as an array.
    if pg_catalog.jsonb_typeof(new.payload -> 'data' -> 'snapshots') = 'object' then
        select pg_catalog.array_agg(deleted.record_id)
          into deleted_snapshot_keys
          from public.gasto_radar_deleted_records as deleted
         where deleted.user_id = new.user_id
           and deleted.entity = 'snapshots';

        if deleted_snapshot_keys is not null then
            new.payload := pg_catalog.jsonb_set(
                new.payload,
                '{data,snapshots}',
                (new.payload -> 'data' -> 'snapshots') - deleted_snapshot_keys,
                true
            );
        end if;
    end if;

    return new;
end;
$function$;

revoke all on function gasto_radar_private.gasto_radar_sync_user_data_before_write()
    from public, anon, authenticated, service_role;

drop trigger if exists gasto_radar_sync_user_data_before_write
    on public.gasto_radar_user_data;
create trigger gasto_radar_sync_user_data_before_write
    before insert or update on public.gasto_radar_user_data
    for each row execute function gasto_radar_private.gasto_radar_sync_user_data_before_write();

-- Mercado Pago columns, event deduplication, and service-only RPCs are added by
-- supabase/migrations/20261206000100_mercadopago_subscriptions.sql.
