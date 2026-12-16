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
- test: add subscription and sync coverage — 22 testes puros-Java (SubscriptionMath + BillingSchedule), todos passando.
- build: prepare Gradle wrapper — `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.properties` criados. `gradle-wrapper.jar` NÃO baixado (sem rede no sandbox).

## Bloqueios / pendentes
- Build APK: sem Android SDK, sem Gradle Wrapper jar → BLOQUEADO POR LIMITAÇÃO DO AMBIENTE.
- Comparação com Supabase remoto: sem service_role key → PENDENTE DE ACESSO.
- Função rapid-task: só existe remotamente; não alterada → PENDENTE DE ACESSO.
- Tornar repositório privado: ferramentas só fazem commit/push → PENDENTE DE AÇÃO DO USUÁRIO no GitHub.
- Deploy das Edge Functions no Supabase: pendente de autorização do proprietário.
- Execução da migration 002 no Supabase: pendente de autorização do proprietário.
- Credenciais Mercado Pago (MERCADOPAGO_ACCESS_TOKEN, MERCADOPAGO_WEBHOOK_SECRET): pendente de configuração no ambiente das Edge Functions.
- Webhook configurado no dashboard do Mercado Pago: pendente de configuração pelo usuário.