# Triagem de chamadas em tempo real — Twilio + Gemini

Este documento descreve a implementação integrada ao backend Spring Boot e ao frontend React existentes. Ela não cria um segundo servidor Node.

## Fluxo implementado

### Persistência e conversa em tempo real

Cada chamada recebida cria um alerta `LIGACAO` no PostgreSQL para `TRIAGE_USER_EMAIL`. O ID do alerta é transmitido como parâmetro do Media Stream. Cada bloco transcrito é salvo como mensagem `CONTATO` e aciona `MessageAiReplyWorker`, que usa Gemini para responder e persiste a resposta como `AUTOMATICO`. O evento SSE `chat-message` atualiza a tela `/analisar/{alertId}` em tempo real.

O áudio não é persistido. Alertas, transcrições textuais e respostas da IA ficam no PostgreSQL. Eventos SSE são transitórios; caso o usuário não esteja conectado, as mensagens continuam disponíveis ao abrir a sessão no histórico.

1. A ligação chega ao número de voz da Twilio e a Twilio envia um `POST /voice`.
2. O backend valida `X-Twilio-Signature` usando o Auth Token da conta.
3. O backend responde TwiML: opcionalmente anuncia a análise, inicia um `<Stream>` seguro e faz `<Dial>` para `FORWARD_TO`.
4. O WebSocket da Twilio envia quadros de áudio G.711 μ-law, 8 kHz, mono. O backend agrupa os dados em blocos de `CHUNK_SECONDS`, converte cada bloco para WAV PCM em memória, pede transcrição e análise ao Gemini `gemini-3.5-flash-lite` e zera os bytes do bloco após o processamento.
5. Resultados (`inicio`, `analise`, `fim`, `erro`) são enviados por SSE apenas à conta indicada em `TRIAGE_USER_EMAIL`.
6. O React pede um ticket SSE temporário autenticado e exibe o último alerta enquanto o usuário está conectado.

O SSE e o áudio são mantidos em memória; esta implementação não grava áudio nem cria registros de ligação no PostgreSQL. A mensagem `fim` encerra o indicador da chamada; análises anteriores permanecem visíveis no aviso da interface.

## Configuração no Render

No serviço Web do backend, configure:

| Chave | Valor | Obrigatória |
|---|---|---|
| `GEMINI_API_KEY` | Chave criada no Google AI Studio | Sim |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite` | Recomendada |
| `PUBLIC_BASE_URL` | URL HTTPS pública do backend, ex. `https://confere-antes-web-a3.onrender.com` (sem `/` final) | Sim |
| `FORWARD_TO` | Telefone que deve receber a chamada, em E.164, ex. `+5511999999999` | Sim |
| `TRIAGE_USER_EMAIL` | E-mail exato de uma conta já cadastrada no Confere Antes que receberá os eventos SSE | Sim |
| `TWILIO_AUTH_TOKEN` | Auth Token secreto da conta Twilio (não é Account SID nem API Key SID) | Sim |
| `TWILIO_STREAM_TOKEN` | Segredo aleatório longo para proteger a URL do WebSocket; o Blueprint pode gerá-lo | Sim |
| `CHUNK_SECONDS` | Duração mínima do bloco antes de chamar a IA; padrão `10`, limitado a 5–30 segundos | Não |
| `ANNOUNCE` | `true` para informar verbalmente que há análise; recomendado para demonstração | Não |

O `render.yaml` declara essas variáveis. `sync: false` significa que os valores secretos/individuais devem ser preenchidos no painel do Render. Não comite chaves. O `PUBLIC_BASE_URL` deve apontar para o backend Spring, e não para o domínio do frontend.

Depois de configurar as variáveis, faça um novo deploy do backend. Verifique nos logs que a aplicação iniciou sem erro antes de ligar para o número.

## Configuração na Twilio

1. Ative uma conta Twilio com acesso a Programmable Voice e compre/associe um número com capacidade de voz. Conta trial pode limitar destinos; verifique o celular de destino na conta.
2. Em **Phone Numbers → Manage → Active numbers → [número] → Voice configuration**, defina **A call comes in** como **Webhook**, método **HTTP POST**, URL `https://SEU-BACKEND.onrender.com/voice`.
3. Salve e faça uma ligação de teste ao número Twilio. A Twilio deve iniciar o streaming e ligar para `FORWARD_TO`.
4. Mantenha o app aberto e autenticado com a conta cujo e-mail está em `TRIAGE_USER_EMAIL`; o aviso de início/resultado aparece sobre as telas do app.

O fluxo implementado é “ligar para o número Twilio e a Twilio encaminhar para `FORWARD_TO`”. Ele não captura automaticamente uma chamada celular já em andamento. Encaminhamento de chamadas ou conferência dependem da operadora, aparelho, plano, país e configuração da chamada; valide isso separadamente antes de anunciar suporte universal.

## Endpoints

- `POST /voice` — webhook público, mas protegido pela assinatura da Twilio.
- `GET /twilio/stream/{TWILIO_STREAM_TOKEN}` — WebSocket usado pela Twilio; a URL inclui um segredo de alta entropia.
- `POST /events/ticket` — endpoint autenticado. Retorna `{ "ticket": "..." }` para abrir um EventSource.
- `GET /events?ticket=...` — SSE com ticket temporário, de uso único e validade de 90 segundos.

No frontend hospedado pelo Render, o proxy `/api` direciona as chamadas do app ao backend, desativa o buffering para SSE e mantém a conexão aberta. O ticket reduz a exposição do JWT, que a API nativa `EventSource` não permite enviar como header.

Eventos SSE são nomeados (não use apenas `onmessage`):

```js
const source = new EventSource(`/api/events?ticket=${encodeURIComponent(ticket)}`);
source.addEventListener("inicio", (event) => console.log(JSON.parse(event.data)));
source.addEventListener("analise", (event) => console.log(JSON.parse(event.data)));
source.addEventListener("fim", (event) => console.log(JSON.parse(event.data)));
source.addEventListener("erro", (event) => console.error(JSON.parse(event.data)));
```

O app já cria o ticket autenticado, reconecta com um ticket novo e mostra a análise recebida. Não reutilize o mesmo ticket em outra conexão.

Exemplo do evento `analise`:

```json
{
  "callSid": "CA...",
  "transcricao": "PESSOA_1: ...",
  "risco": 82,
  "nivel": "high",
  "sinais": [{"tipo": "...", "descricao": "...", "evidencia": "..."}],
  "recomendacao": "BLOCK_AND_REPORT",
  "maiorRisco": "...",
  "confianca": 0.91
}
```

## Teste ponta a ponta

1. Confirme que `GEMINI_API_KEY`, `PUBLIC_BASE_URL`, `FORWARD_TO`, `TRIAGE_USER_EMAIL`, `TWILIO_AUTH_TOKEN` e `TWILIO_STREAM_TOKEN` estão definidos no backend.
2. Faça login no frontend com a conta indicada em `TRIAGE_USER_EMAIL` e deixe a aplicação aberta.
3. Ligue de outro telefone para o número Twilio e fale frases de teste, sem usar dados pessoais ou reais. Para uma demonstração controlada, diga frases fictícias com pedido de código, transferência ou instalação de aplicativo.
4. A chamada deve tocar no destino `FORWARD_TO`; no app devem aparecer o início e resultados periódicos com transcrição, score e sinais.
5. Confira os logs do backend para erros de webhook, WebSocket ou Gemini. O servidor não deve registrar payloads de áudio nem transcrições integrais.
6. Teste uma ligação sem fala e uma chamada encerrada antes de `CHUNK_SECONDS`; o último bloco parcial é processado quando a stream termina.

Execute os testes do backend na pasta `Configs` com `mvn test` e os testes/build do frontend na pasta `Frontend` com `npm test` e `npm run build`.

## Privacidade, segurança e limites

- A Twilio e o Google recebem/processam dados de áudio/transcrição para prestar o serviço. “Não gravar no aparelho” não significa que os provedores não processem dados; revise termos, retenção, consentimento e obrigações da LGPD antes de uso real.
- O anúncio está habilitado no Blueprint (`ANNOUNCE=true`). Mantenha um aviso claro e obtenha consentimento apropriado.
- A conta destino dos eventos é única por serviço (`TRIAGE_USER_EMAIL`); é uma configuração adequada para o protótipo/demonstração. Para múltiplos usuários, será preciso associar cada chamada de modo confiável a uma conta e persistir sessões.
- Eventos e tickets são em memória: reinício/deploy perde sessões SSE ativas; múltiplas instâncias Render não compartilham eventos. O plano Free pode suspender o serviço e atrasar/fazer expirar o webhook de voz. Para demonstração ao vivo, use instância sempre ativa e valide as janelas de timeout da Twilio.
- O serviço chama Gemini duas vezes por bloco (transcrição + avaliação). Blocos menores reduzem latência, mas aumentam chamadas/custos e podem piorar a transcrição; blocos maiores atrasam alertas. Confira os limites e preços atuais do Google e da Twilio.
- A análise é probabilística. Não bloqueia chamadas nem toma decisões automaticamente; score e recomendação são apoio ao usuário.
- Para produção, ainda são recomendados: persistência do resultado sem áudio, associação por usuário em vez de destino fixo, controle de custos/limites, monitoramento, consentimento/retention policy, testes de carga e fallback quando a IA estiver indisponível.
