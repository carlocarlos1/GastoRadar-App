# Project notes

## Envio para GitHub
- Repositório vinculado: `carlocarlos1/GastoRadar-App` (branch `main`). Use `git_commit` para commitar/enviar; não há git CLI no sandbox.
- O git da plataforma bloqueia o commit de qualquer arquivo `.env*` (ex.: `.env.example`) por segurança, independentemente do `.gitignore`. Os nomes das variáveis de ambiente necessárias estão documentados no `README.md`.
- Os segredos reais (Supabase service role, tokens Mercado Pago, webhook secret) são lidos apenas de variáveis de ambiente (`Deno.env.get`) nas Edge Functions. A única chave no código é a publishable do Supabase em `SupabaseClient.java` (pública por design).
