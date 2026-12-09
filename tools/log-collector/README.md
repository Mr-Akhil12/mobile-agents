# Log collector

The app's Diagnostics screen can upload its event log, so a developer can see what happened on the phone without
copying logs by hand. Uploads go to this collector, a single Python file that uses only the standard library.
It runs on your own computer and stores events in SQLite at `~/AI/agent-logs/events.db`.

Uploads are off by default. They are HTTPS only, and go only to the address you type into the app.

## Set up once

1. Install [Tailscale](https://tailscale.com/download) on the computer and on the phone, and sign in to the same
   account on both.
2. In the Tailscale admin console, open DNS and turn on MagicDNS and HTTPS Certificates.
3. On the computer, start the collector and publish it to your tailnet:

   ```powershell
   python tools\log-collector\collector.py serve        # prints the upload token on first run
   tailscale serve --bg 8787                             # https://<computer>.<tailnet>.ts.net -> 127.0.0.1:8787
   ```

   `tailscale serve` is reachable only from your own tailnet devices. It opens no port to the internet or your Wi-Fi,
   so Windows Firewall needs no change. At home the traffic goes directly over your Wi-Fi; away, it goes through
   Tailscale.
4. On the phone, open Local Agents → Diagnostics, then:
   1. Paste the `https://…ts.net` address and the token, and tap Save.
   2. Tap Test connection.
   3. Turn on Upload logs.

   The events already on the phone are sent first.

## Reading logs

```powershell
python tools\log-collector\collector.py tail -n 60                  # newest events, oldest first
python tools\log-collector\collector.py tail --kind "turn.*" --since 2h
python tools\log-collector\collector.py tail --turn <turn-id> --full     # one request end to end, with payloads
python tools\log-collector\collector.py tail --level error --full
python tools\log-collector\collector.py sql "select kind, count(*) n from events group by kind order by n desc"
```

## Event kinds

| Kind | What it records |
|---|---|
| `app.start`, `app.crash`, `app.foreground` | Process start (device, Android, RAM); uncaught exceptions with stack traces; moving to and from the background |
| `turn.start` / `turn.end` | The request, settings and tools offered; the answer, total time, tool count and token metrics |
| `llm.response` | Each model response: content, tool calls, prompt and cached tokens, prefill and decode timings |
| `tool.call` / `tool.result` | Tool name and arguments; the full ToolResult and how long it took |
| `turn.budget`, `turn.repair`, `turn.rejected`, `turn.error`, `turn.cancelled` | Why a turn went wrong |
| `model.load`, `model.warm` | Load time and file size; how long the system-prompt prefill took |
| `voice.*`, `ui.status` | Speech recognition, transcripts, text-to-speech, and every status line the app showed |
| `screen.service` | Screen control connected or disconnected |

## Upload format

The app sends `POST /v1/events` with `Authorization: Bearer <token>`. The body is gzip-compressed newline-delimited
JSON. Each event has `id`, `ts` (epoch ms), `kind`, `level`, `msg`, `session`, `device`, `app_version`, and optionally
`turn` and `data`. Resent events are ignored by `id`.

`GET /v1/ping` checks the token.
