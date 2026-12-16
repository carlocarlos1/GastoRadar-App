# Gasto Radar

Aplicativo Android para acompanhar gastos recorrentes e assinaturas, visualizar informações de serviços, organizar cobranças e gerenciar recursos associados à conta do usuário.

## Estrutura

- `app/`: aplicativo Android nativo em Java, com recursos XML, imagens, fontes e sons.
- `supabase/functions/`: funções Edge para operações de assinatura e consulta de acesso Pro com Mercado Pago.
- `supabase/manual/`: SQL complementar que deve ser aplicado manualmente no projeto Supabase quando indicado.
- `BRAND_ASSET_AUDIT.md`: auditoria dos recursos visuais de marcas utilizados no aplicativo.

## Requisitos

- JDK 21
- Gradle compatível com o Android Gradle Plugin declarado na raiz
- Android SDK Platform 36 e Build Tools 36.0.0
- Node.js e npm, caso seja necessário trabalhar com as dependências auxiliares
- Supabase CLI, para publicar e administrar as Edge Functions

## Compilar o Android

```bash
gradle assembleDebug
```

O projeto não inclui Gradle Wrapper. Use uma instalação local compatível do Gradle.

## Supabase

1. Crie ou selecione o projeto Supabase.
2. Configure os segredos necessários no ambiente das Edge Functions. Consulte `.env.example` apenas como referência de nomes; nunca coloque valores reais nesse arquivo.
3. Revise e aplique o SQL em `supabase/manual/` no SQL Editor quando necessário.
4. Publique as funções de `supabase/functions/` usando a Supabase CLI.

As funções usam variáveis de ambiente para a URL e as chaves do Supabase e para as credenciais do Mercado Pago. **Nunca versione chaves secretas, tokens de acesso, arquivos `.env` ou keystores.**

Variáveis de ambiente necessárias (nomes — valores reais apenas no ambiente do Supabase):

- `SUPABASE_URL` — URL do projeto Supabase.
- `SUPABASE_PUBLISHABLE_KEY` / `SUPABASE_ANON_KEY` — chave publicável (pública).
- `SUPABASE_SERVICE_ROLE_KEY` / `SUPABASE_SECRET_KEY` — chave de serviço (secreta, só no servidor).
- `MERCADOPAGO_ENVIRONMENT` — `test` ou `production`.
- `MERCADOPAGO_ACCESS_TOKEN` — token de acesso do Mercado Pago.
- `MERCADOPAGO_WEBHOOK_SECRET` — segredo de validação do webhook.

## Integrações

- Supabase Auth e armazenamento sincronizado por usuário.
- Mercado Pago para operações de assinatura e verificação de acesso.
- Login Google e integração Spotify no aplicativo Android.

Os identificadores públicos de cliente e a chave publicável do Supabase não substituem as credenciais secretas do servidor. As funções administrativas devem usar apenas segredos configurados no ambiente do Supabase.

## Observações de manutenção

- `supabase/functions/mp-return/index.ts` está vazio nesta cópia e precisa ser implementado ou removido da configuração antes de depender desse endpoint.
- O arquivo `app/build.gradle` configura assinatura de release por variáveis de ambiente. Configure-as apenas em ambiente local/CI seguro.
- Antes de uma publicação de produção, valide as políticas RLS, os segredos das Edge Functions, os URLs de retorno e os webhooks do Mercado Pago.
