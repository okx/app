# APP/1 Seller SDK — Example Servers

One runnable axum seller server per intent, using the APP/1 Rust Seller SDK
(`app-seller` + `app-facilitator` + `app-transport-axum`). Each server issues a
`402 WWW-Authenticate: Payment` challenge, accepts the buyer's replayed
`Authorization: Payment …` credential, forwards it to the Facilitator, and
returns a `Payment-Receipt`.

## Environment

All servers read:

| Var | Meaning |
|---|---|
| `APP_FACILITATOR_URL` | **domain only**, e.g. `https://host` (the SDK appends `/api/v6/pay/app/v1`) |
| `OKX_API_KEY` / `OKX_SECRET_KEY` / `OKX_PASSPHRASE` | AK auth to the Facilitator (passphrase optional) |
| `PAY_TO_ADDRESS` | seller recipient (`0x`, lowercase) |
| `TOKEN_ADDRESS` | settlement token (`0x`) |
| `CHAIN_ID` | eip155 chain id (default `196` = X Layer) |

`session_server` additionally needs `CHANNEL_CONTRACT` and `SELLER_PRIVATE_KEY`
(the payee EIP-712 signer; its address is used as the recipient/payee).

## Run

```bash
# charge — one-shot exact ($0.002 /weather)
cargo run --example charge_server          # http://localhost:4031

# upto — variable up to a ceiling ($0.005 POST /llm)
cargo run --example upto_server            # http://localhost:4032

# subscription — recurring (GET /basic or /pro) + POST /admin/charge/:offerId
cargo run --example subscription_server --features signer # http://localhost:4034

# session — channel open/voucher/close (needs signer feature + private key)
cargo run --example session_server --features signer   # http://localhost:4033
```

## Testing with the buyer CLI

1. Start a server, e.g. `cargo run --example charge_server`.
2. Point the buyer (OKOnchainOS CLI) at the paid route — it hits the 402, signs,
   and replays:
   ```bash
   # buyer sees WWW-Authenticate: Payment protocol="app/1", intent="charge"
   onchainos payment app charge --challenge '<WWW-Authenticate value>'
   # replay Authorization: Payment <...> to the same URL → Payment-Receipt
   ```
3. Session uses `POST /session/manage` for Open, Topup, Voucher, and Buyer Close.
   Seller settlement uses `POST /admin/settle/:offerId`; cached-voucher close uses
   `POST /admin/close/:offerId`.

## Lifecycle quotes, retries, and expiry

### Example correctness requirements

- Subscription content and change-quote requests use
  `Seller::authorize_subscription`, not signature verification alone. The
  authoritative subscription must belong to this merchant, match the token and
  requested plan, and retain paid service entitlement. Cancellation can stop
  future billing while the already-paid service period remains available.
- Payment credentials must match the target plan, period price, create/change
  operation and, for change routes, the offerId in the URL. Each new change quote
  gets a fresh salt; retries reuse the original recorded quote and credential.
- Session records the opening Challenge before returning HTTP 402. Open/Topup,
  Close and management responses report `ok=true` only when both receipt success
  and status confirm settlement. Upto withholds service output for pending,
  timeout or failed settlement and returns the receipt for reconciliation.
- `/cancel` and `/cancel-pending` preserve their JSON responses and also return
  the backend cancellation result in the `Payment-Receipt` header. Missing backend
  metadata or an empty transaction reference is not synthesized; Buyer resolve
  can still reject an incomplete receipt.
- Examples use MemoryStore: restarting loses issued quotes and attempt journals,
  not on-chain subscriptions or channel balances. Production needs durable
  storage and authenticated, restricted management routes; do not expose the demo
  admin endpoints publicly.

## Debug logging (request/response params)

The SDK logs every facilitator call — request out-params and response in-params —
at `debug` level via the `log` facade. The example servers initialise
`env_logger`, so set `RUST_LOG`:

```bash
RUST_LOG=debug cargo run --example charge_server
# … on each facilitator call you'll see, for all 10 endpoints:
# APP/1 facilitator → POST /api/v6/pay/app/v1/settle body={"challenge":{…},"payload":{…}}
# APP/1 facilitator ← POST /api/v6/pay/app/v1/settle 200 body={"success":true,"status":"success",…}
```

Narrow to just the SDK: `RUST_LOG=app_facilitator=debug`. The AK secret lives in
request headers and is never logged (only path / body / status / response body).
In your own integration, plug any `log`-compatible backend (env_logger,
tracing-log, …) to surface the same lines.

## Signer notes

`charge` / `upto` / `subscription` need **no seller signer** — the buyer signs and
the seller forwards. `session` (voucher settle / close) and refund need the payee
to sign an EIP-712 `SettleAuthorization` / `CloseAuthorization` / `seller-eip3009`;
`session_server` shows this via `ExampleSigner` (local key, `--features signer`).
In production sign via a wallet/KMS, never a raw env key.
