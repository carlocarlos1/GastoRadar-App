-- Gasto Radar: Migration 002 — Disputa em análise (in_mediation) não revoga acesso Pro pago.
--
-- Problema corrigido:
--   A RPC gasto_radar_apply_mp_event revogava imediatamente o acesso Pro
--   (plan = 'free') sempre que o pagamento do Mercado Pago estava em
--   análise de disputa (in_mediation). Isso retirava o acesso do usuário
--   durante um período já pago, o que fere a regra de negócio.
--
-- Solução:
--   Remover 'in_mediation' da cláusula de revogação imediata. Agora apenas
--   'refunded' (reembolso integral confirmado) e 'charged_back' (chargeback
--   desfavorável) revogam o acesso imediatamente. Uma disputa em análise
--   preserva o acesso até current_period_end (guard de período pago).
--
-- Pré-requisitos:
--   - Tabela public.gasto_radar_entitlements já existente.
--   - Tabela public.gasto_radar_mp_webhook_events já existente.
--   - RPC gasto_radar_apply_mp_event já instalada (versão anterior).
--
-- Efeitos:
--   - Substitui (CREATE OR REPLACE) a RPC pública sem alterar a assinatura.
--   - Não duplica triggers, índices nem políticas RLS.
--   - Não apaga nem migra dados existentes.
--   - Seguro para execução controlada em ambiente de homologação.
--
-- Não execute esta migration no Supabase remoto sem autorização do proprietário.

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
               -- Revogação imediata apenas para reembolso confirmado ou chargeback.
               -- 'in_mediation' (disputa em análise) NÃO revoga: o acesso é preservado
               -- pelo guard de período pago abaixo até current_period_end.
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
       and e.provider_subscription_id = p_subscription_id;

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
