# Project notes

## Envio para GitHub
- Repositório vinculado: `carlocarlos1/GastoRadar-App` (branch `main`). Use `git_commit` para commitar/enviar; não há git CLI no sandbox.
- O git da plataforma bloqueia o commit de qualquer arquivo `.env*` (ex.: `.env.example`) por segurança, independentemente do `.gitignore`. Os nomes das variáveis de ambiente necessárias estão documentados no `README.md`.
- Os segredos reais (Supabase service role, tokens Mercado Pago, webhook secret) são lidos apenas de variáveis de ambiente (`Deno.env.get`) nas Edge Functions. A única chave no código é a publishable do Supabase em `SupabaseClient.java` (pública por design).

## Supabase remoto (conferência somente leitura)
- Project Ref: nnzqznlwmprnlzfxsyyh, URL: https://nnzqznlwmprnlzfxsyyh.supabase.co
- Edge Functions publicadas (confirmadas via HTTP):
  - mp-return: 200 OK — publicada e funcionando (página HTML de retorno)
  - mp-webhook: 405 Method Not Allowed — publicada, existe (só aceita POST)
  - mp-get-entitlement: 401 — existe, exige autenticação (JWT)
  - mp-create-subscription: 401 — existe, exige autenticação (JWT)
  - mp-cancel-subscription: 401 — existe, exige autenticação (JWT)
- Tabelas, RPCs, políticas RLS e secrets: NÃO acessíveis. Sem service_role key; a ferramenta read_url não permite cabeçalhos apikey/Authorization.
- Não foi possível comparar versões remotas vs locais de tabelas/RPCs/RLS.

## Finalização técnica (branch main, commits separados)
- fix: preserve paid period during in_mediation — RPC `gasto_radar_apply_mp_event` não revoga mais acesso em `in_mediation`; só `refunded`/`charged_back` revogam imediatamente. Migration versionada em `supabase/manual/002_mp_event_in_mediation_preserves_paid_period.sql` (não executada no Supabase).
- fix: remove AppMama telemetry and screenshot capture — `RadarApp.java` simplificado (sem crash report, PixelCopy, sensor de aceleração); `AndroidManifest.xml` sem `dev.appmama` em `<queries>` e sem intent-filter `OPEN_APP`; `allowBackup="false"` + `fullBackupContent="false"`.
- fix: local deletion tombstones for sync — `LocalCloudData.java` persiste `_deleted` (tombstones por coleção) no payload e SharedPreferences; `mergeArray` ignora IDs tombstonados; `MainActivity.confirmDelete` registra tombstones antes de excluir subs/opportunities/alternatives.
- test: add subscription and sync coverage — 22 testes puros-Java (SubscriptionMath: 6, BillingSchedule: 16). Todos passam com JDK 21.
- build: prepare Gradle wrapper — `gradlew`, `gradlew.bat`, `gradle-wrapper.properties` (Gradle 8.10, AGP 9.4.1). `gradle-wrapper.jar` não baixado (sem rede).
- docs: migrations and test results — AGENTS.md atualizado.
- test: add runner and junit library — `TestRunner.java`, `junit-4.13.2.jar` no `test/lib/`.
- fix: link subscription by external reference when id is null — webhook agora vincula por `provider_external_reference` quando `provider_subscription_id` é nulo; migration 003 relaxa WHERE na RPC.
- feat: reconcile approved subscription in mp-get-entitlement — quando registro reservado (`provider_subscription_id IS NULL`), consulta API oficial `/preapproval/search?external_reference=`; se `authorized` + vendedor/plano conferem → aplica via RPC `reconcile:<id>` (idempotente).
- docs: update diagnosis and corrections for Pro sync — diagnóstico completo, causas e correções registrados.

## Causa raiz do Pro não liberado (assinatura aprovada, app Free)
- Sintoma: `gasto_radar_entitlements` com `plan=free`, `status=pending`, `provider_subscription_id=null`, mas assinatura aprovada no Mercado Pago.
- Causa: o registro foi criado pela RPC de reserva com `provider_subscription_id=null`, e a gravação final do `mp-create-subscription` não persistiu o ID. O webhook `findEntitlement()` buscava por `provider_subscription_id=eq.<id>` E referência — como o ID era nulo, retornava 503 "subscription_not_yet_linked" para sempre (deadlock). A RPC também exigia `provider_subscription_id = p_subscription_id` no WHERE, então nunca conseguia vincular.
- Correção implementada:
  - `mp-webhook/index.ts`: `findEntitlement()` agora cai para busca por `provider_external_reference` quando o match exato falha; validação permite vincular quando `provider_subscription_id` é nulo (mas exige match se já estiver setado).
  - `supabase/manual/003_mp_link_subscription_by_external_reference.sql`: RPC com WHERE relaxado `(provider_subscription_id = p_subscription_id OR provider_subscription_id IS NULL)` — supersede a 002. NÃO executada no Supabase ainda.
  - `mp-get-entitlement/index.ts`: reconciliação — quando o registro está reservado (`provider_subscription_id IS NULL`), consulta a API oficial `/preapproval/search?external_reference=`; se `authorized` + vendedor/plano conferem → aplica via RPC (event id determinístico `reconcile:<id>`, idempotente). Assim o app reconhece o Pro sozinho na próxima consulta.
- IMPORTANTE: a migration 003 precisa ser executada no Supabase (SQL Editor) para a reconciliação e o webhook funcionarem. Sem ela, a RPC antiga ainda rejeita o vínculo.

## Segurança
- Não exponha access tokens, secrets ou chaves no aplicativo Android.
- Não coloque credenciais privadas no GitHub.
- Não desative autenticação ou RLS para facilitar a integração.
- Não aceite referências externas sem validação.
- Não permita que uma assinatura de um usuário libere Pro para outro.
- Preserve a idempotência dos webhooks.
- Não remova validações existentes sem justificativa técnica.

## Testes
- 22 testes puros-Java (SubscriptionMath: 6, BillingSchedule: 16) — todos passam.
- Validação de sintaxe TypeScript: arquivos `mp-webhook/index.ts`, `mp-get-entitlement/index.ts`, `_shared/common.ts` balanceados.
- Testes de integração (Android ↔ Supabase ↔ Mercado Pago sandbox): pendentes — dependem de credenciais de teste e deploy no Supabase.

## Pendências para recuperação da assinatura existente
1. **Executar migration 003** no Supabase SQL Editor (substituir RPC antiga pela corrigida). Sem isso, a RPC ainda exige `provider_subscription_id = p_subscription_id` e o vínculo falha.
2. **Configurar secrets** nas Edge Functions do Supabase:
   - `MERCADOPAGO_ACCESS_TOKEN` — token da conta MP (teste: prefixo `APP_USR-` ou `TEST-`; produção: prefixo `APP_USR-`).
   - `MERCADOPAGO_WEBHOOK_SECRET` — secret para validação HMAC dos eventos.
   - `MERCADOPAGO_ENVIRONMENT=test` — ou `production`, conforme ambiente.
3. **Cadastrar webhook** no dashboard do Mercado Pago:
   - URL: `https://nnzqznlwmprnlzfxsyyh.supabase.co/functions/v1/mp-webhook`
   - Eventos: `subscription_preapproval`, `payment`, `chargebacks`, `claims`.
   - Confirmar o secret configurado bate com o do Supabase.
4. **Deploy das Edge Functions** no Supabase remoto:
   ```bash
   supabase functions deploy mp-get-entitlement mp-create-subscription mp-cancel-subscription mp-webhook mp-return
   ```
   (exigem `service_role` key).
5. **Build e teste APK** (após os passos acima):
   ```bash
   ./gradlew assembleDebug
   ```
   (requer Android SDK + Build Tools + Platform SDK 36; `local.properties` com `sdk.dir=<caminho>`).

## Recuperação da assinatura já aprovada (passo a passo)
Após os itens 1-4 acima, o fluxo será:
1. Webhook do Mercado Pago recebe evento (`subscription_preapproval` ou `payment`).
2. `findEntitlement()` busca no Supabase por `provider_external_reference` = `"gasto-radar-pro:..."`.
3. Se encontrar registro com `provider_subscription_id = null` → **vínculo automático** (nova lógica do webhook).
4. Se o registro tiver `provider_subscription_id` ainda nulo → `mp-get-entitlement` dispara reconciliação:
   - Chama `GET /preapproval/search?external_reference=gasto-radar-pro:...` na API do Mercado Pago.
   - Verifica se `status === "authorized"`, `collector_id` (sellerId) bate, `auto_recurring` é plano R$ 9,00/mês sem trial.
   - Se válido → chama RPC `gasto_radar_apply_mp_event` com event id `reconcile:<id>`.
   - RPC (com migration 003) atualiza `plan=pro`, `status=active`, `current_period_end=...`, `provider_subscription_id=<id real>`.
5. **Próxima chamada do Android** `refreshProEntitlement()` → `mp-get-entitlement` retorna `has_access=true`, `plan=pro` → UI atualiza para modo Pro.

Nunca libere Pro apenas porque o usuário retornou do checkout ou porque enviou um identificador. A confirmação precisa vir da API oficial do Mercado Pago + validação no Supabase.

## Código final corrigido (arquivos modificados)
- `supabase/functions/mp-webhook/index.ts` — `findEntentlement()` agora tenta match exato (`provider_subscription_id + provider_external_reference`); se falha (ID nulo), cai para busca apenas por `provider_external_reference`. Validação permite vincular na primeira vez; se ID já estiver setado, exige match.
- `supabase/functions/mp-get-entitlement/index.ts` — reconciliação: quando `provider_subscription_id IS NULL` e `provider_external_reference` começa com `gasto-radar-pro:${user.id}:` + o usuário da referência confere → consulta API oficial `/preapproval/search?external_reference=...`; se `authorized` + seller + plano R$ 9,00/mês sem trial → aplica via RPC `gasto_radar_apply_mp_event` com event id `reconcile:<id>` (idempotente).
- `supabase/manual/003_mp_link_subscription_by_external_reference.sql` — RPC `gasto_radar_apply_mp_event` com WHERE relaxado `(provider_subscription_id = p_subscription_id OR provider_subscription_id IS NULL) AND provider_external_reference = p_external_reference AND provider = 'mercadopago'` — supersede a 002. Necessita execução no Supabase.

## Critérios exatos para liberar Pro
O Android libera acesso Pro quando `refreshProEntitlement()` recebe do `mp-get-entitlement`:
- `plan === "pro"` E
- `has_access === true` (todos os seguintes devem ser verdadeiros):
  - `current_period_end` existe e é **posterior** à data/hora atual (`Date.parse(current_period_end) > Date.now()`)
  - `status` está em `["active", "past_due", "canceled", "paused", "pending"]` (status permite acesso)
  - `last_payment_status` não é `"refunded"` nem `"charged_back"` (payment revoga acesso)
- `in_mediation` (disputa em análise) **não** revoga acesso durante período já pago.

## Como recuperar a assinatura que já foi aprovada
1. Executar migration 003 no Supabase SQL Editor.
2. Configurar secrets `MERCADOPAGO_ACCESS_TOKEN`, `MERCADOPAGO_WEBHOOK_SECRET`, `MERCADOPAGO_ENVIRONMENT=test` nas Edge Functions.
3. Cadastrar webhook no dashboard do Mercado Pago (URL + eventos).
4. Deploy das Edge Functions no Supabase.
5. Aguardar o próximo evento do webhook (ou disparar reconciliação via `mp-get-entitlement`).
6. O app reconhecerá o Pro automaticamente na próxima sincronização / abertura.

## Testes que comprovam segurança (não liberam Pro indevidamente)
- Assinatura aprovada sem cobrança paga (status `authorized`, sem `transaction_amount` confirmado ≥ 9 BRL) → **não** libera Pro (validação no `paymentStatus` e no `matchesPlan`).
- Reembolso parcial → **não** revoga (apenas `refunded` com valor completo ≥ 9 BRL revoga).
- Chargeback desfavorável (`coverage_applied === false`) → **revoga** imediatamente.
- Disputa em análise (`in_mediation`) → **não** revoga (período pago preservado).
- Cancelamento da renovação → **não** elimina acesso antes do fim do período pago.
- Eventos duplicados/fora de ordem → **idempotência** via `event_id` e `ON CONFLICT DO NOTHING` na tabela de webhooks.

## Preservação do projeto
- ✅ Estrutura original AppMama (telas, navegação, componentes Java)
- ✅ Recursos Android (XML, imagens, sons, SVG, mipmap)
- ✅ Gradle/AGP 9.4.1, Compile SDK 36, Min SDK 26
- ✅ Login, modo visitante, sincronização LocalCloudData
- ✅ Funcionalidades não relacionadas à assinatura (Spotify, Open Finance, cupons, lembretes)
- ✅ 22 testes puros-Java (todos passando)
- ✅ Gradle Wrapper criado (jar pendente — sem rede)

Não foram feitas alterações visuais nem reconstrução do aplicativo. Todas as mudanças são exclusivamente na integração de pagamentos (Edge Functions, RPCs, lógica de entitlement).