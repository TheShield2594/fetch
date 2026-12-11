# AI recommendations (provider)

Settings › "Your account" › "AI recommendations" (`/settings?section=ai`,
`components/settings/AiSettings.tsx`): the account's own OpenAI-compatible chat
model, which picks titles for Discover. API (`routes/ai.ts`):
- `GET|POST|DELETE /ai/config`;
- `POST /ai/test`;
- `POST /recommendations/ai/refresh`;
- `GET /recommendations/ai?type=movie|series`.

## Sub-features

- Combobox "Provider": OpenAI, Google Gemini, Groq, NVIDIA, Ollama (local),
  OpenRouter, Custom. Each fills "Endpoint URL". Then "API Key", "Model", "Max
  tokens" (raised to 2048 at least), and "Advanced: edit raw JSON" (textbox "Raw
  JSON configuration").
- "Test Connection" sends one tiny chat ("Reply with the single word OK…") from
  the server and says "Connected." (with "Model replied: …" when the answer comes
  back in the expected field) or the reason.
- "Save Config" → badge "Configured". The key is stored and never sent back:
  `GET /ai/config` shows `Authorization: "Bearer ****"`, and the box is empty
  after a reload. A test or refresh with the box empty uses the saved key, as
  long as the endpoint's origin hasn't changed.
- "Remove" → confirm "Remove the AI configuration?" ("The AI picks on Discover
  stop for every profile on your account…") → "Remove".
- Reach: as for notifications, only the admin's account may use a private or
  loopback endpoint (Ollama on the LAN).

## How to get to it (user POV)

Settings → AI recommendations.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/ai-recommendations.cjs
```

A stand-in `/v1/chat/completions` on 127.0.0.1 records each request and
answers "OK" to the test and a one-title JSON list to anything else. The
journey:
- Custom provider, the stand-in's URL, a made-up key, model `verify-model-1` →
  Test: one request arrives, with the key and the model;
- Save → "Configured"; `/ai/config` doesn't hold the key;
- reload: the box is empty, and a second test still sends the real key;
- through the API, because the website has no button for it (Discover's AI row
  asks for picks and needs TMDB): `POST /recommendations/ai/refresh` →
  `{refreshed: true}`. The stand-in gets the
  "You are a movie recommendation engine…" prompt with the taste profile;
  `GET /recommendations/ai?type=movie` → `{metas: []}`;
- Remove → "Not configured", and `/ai/config` is `null`.

## Gotchas

- The picks come back empty offline: the routes need TMDB (`getTmdb`) to turn
  the model's titles into cards, so Discover's AI row can't be checked without a
  key. The journey proves the request side only, and only against the stand-in:
  a real provider's answers stay unverified.
- The made-up key is blanked before every proof, and in a catch before the run's
  own failure proof. A first draft without that catch left the key in a failure
  snapshot (deleted).
- The "AI recommendations refresh" job in Sync status runs the same refresh for
  every configured account on a schedule.
