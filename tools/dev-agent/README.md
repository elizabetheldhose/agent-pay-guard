# Limely dev agent (DEV ONLY)

A tiny command-line stand-in for an AI shopping agent, for testing InstantTrust by hand. It needs Node 18+ and has no dependencies.

The agent holds an Ed25519 **private** key in `.keys/<name>.json`. That folder is gitignored, and the key never leaves this machine. Every request it makes is signed with that key. The agent never handles a session cookie: you connect it by pasting its **public** key on the Limits page.

The agent calls the backend directly, at `LIMELY_API` (default `http://localhost:8080`). Its two endpoints need no `Origin` header.

## Manual test

Start PostgreSQL and Redis (`docker compose up -d`), the backend (`.\run-backend.ps1`) and the frontend (`npm run dev` in `frontend/`). Then:

1. **Sign in** at <http://localhost:3000/login>. In the dev profile, the code is printed in the backend console.
2. **Create a key and connect it.**
   ```
   node tools/dev-agent/agent.mjs keygen --name helper
   ```
   On **Limits → Connect an agent**, paste the printed public key and click **Connect agent**. Then copy the ID the page shows and link it:
   ```
   node tools/dev-agent/agent.mjs link --name helper --agent-id <id>
   ```
3. **Approve limits.** Go to **Limits → Set new limits**.
   - Use **Edit** on each row. For example: ₹500 weekly, ₹250 per order, and ask first for new sellers and orders over ₹250. Leave *Limely Fresh* as the trusted seller.
   - Use **+ Add** to add *Fruits*. No category is allowed until you add one.
   - Read the exact text under "Exactly what you're approving", then click **Approve these limits**.
   - Copy the mandate ID from the limits card.
4. **Get an APPROVED attempt.** Put 2 × Robusta Banana in the cart (₹129 with fees), then run:
   ```
   node tools/dev-agent/agent.mjs snapshot --name helper
   node tools/dev-agent/agent.mjs attempt  --name helper --mandate <mandate id>
   ```
5. **Replay it**, which should be rejected with `NONCE_REUSED`:
   ```
   node tools/dev-agent/agent.mjs replay --name helper
   ```
   `resend` instead reuses the same Idempotency-Key and gets the stored decision back.
6. **Exceed the weekly limit**, which should be rejected with `WEEKLY_LIMIT`. Repeat `snapshot` and `attempt` until the week's budget runs out. Each snapshot can be paid only once.
7. **Get a NEEDS_USER attempt from a new seller.** Swap the cart to Kashmir Apple (sold by GreenCart Traders, which isn't trusted), then run `snapshot` and `attempt` again. The attempt appears under **Needs your OK** on the Limits page. Click **Approve** there.

   Keep enough weekly budget for this step. Approving re-checks every limit, so a used-up week turns the approval into `WEEKLY_LIMIT`.
8. **Revoke the agent.** Under **Agents** on the Limits page, click **Revoke**, then **Yes, revoke**. The next `snapshot` or `attempt` gets 401 `SIGNATURE`, and the agent's limits show as revoked.

   A payment left in **Needs your OK** for 24 hours shows as **Expired** and can't be approved any more.
9. **Check the ledger.** The Limits page shows **Chain verified**. You can also call `GET /api/trust/ledger/verify` directly.

10. **Watch an approved payment get paid.** An `APPROVED` attempt is now charged by the backend within a second:
   ```
   node tools/dev-agent/agent.mjs status last --name helper --watch
   node tools/dev-agent/agent.mjs charges
   ```
   `status` shows the gate decision and the payment's progress (`PENDING`, `EXECUTING`, `UNKNOWN`, `SUCCEEDED`, `FAILED`, `MANUAL_REVIEW` or `CANCELLED`). `charges` lists what the fake processor really charged and how many times each key was sent. The Limits page shows the same under **Recent payments**.
11. **Make the processor misbehave.** The fake processor only exists under the dev profile. Pick a mode, then run `snapshot` and `attempt` again:
   ```
   node tools/dev-agent/agent.mjs fault <MODE> [--sticky]     # one-shot unless --sticky
   node tools/dev-agent/agent.mjs fault clear
   ```
   | Mode | What you should see |
   | --- | --- |
   | `DECLINE` | `FAILED`; the weekly bar on the Limits page goes back down (the budget is returned) |
   | `CHARGE_THEN_TIMEOUT` | `EXECUTING`, then `UNKNOWN` after about 5 s ("Checking with the bank…"), then `SUCCEEDED`; `charges` shows exactly 1 charge, sent 1x |
   | `TIMEOUT_NO_CHARGE` | `UNKNOWN`, then the charge is sent again with the same key, then `SUCCEEDED` |
   | `ERROR_500_AFTER_CHARGE` | `UNKNOWN`, found by a status query, then `SUCCEEDED`; 1 charge |
   | `ERROR_500_NO_CHARGE` | `UNKNOWN`, re-sent with the same key, then `SUCCEEDED`; 1 charge |
   | `SLOW` | a 2 s delay, then `SUCCEEDED` |

   With `fault ERROR_500_NO_CHARGE --sticky`, the payment retries with growing delays and after 8 tries ends as **Needs review**, keeping its reservation. Run `fault clear` afterwards.
12. **Kill the backend in the middle of a payment.** This must still end with exactly one charge.
   1. `node tools/dev-agent/agent.mjs fault CHARGE_THEN_TIMEOUT`
   2. `snapshot`, then `attempt`. The processor stores the charge at once and then stalls for 7 s, so the backend is waiting for it. Within the next **4 seconds** (while `status last` still says `EXECUTING`), stop the backend (Ctrl+C or kill the process).
   3. Start it again (`.\run-backend.ps1`).
   4. `node tools/dev-agent/agent.mjs status last --name helper --watch`. The payment stays `EXECUTING` until its 30 s lease runs out, then the backend asks the processor about its key and ends `SUCCEEDED`.
   5. `node tools/dev-agent/agent.mjs charges` shows **one** charge for it, sent **1x**. Nothing was charged twice, and nothing was lost.
13. **Revoke before it starts.** Revoking a mandate or an agent cancels payments that have not started yet (the page shows **Cancelled (budget returned)**), but never one that is already `EXECUTING` or `UNKNOWN`.

Options: `attempt --amount <paise>` sends a wrong amount (expect `PRICE_MISMATCH`), and `--snapshot <id> --hash <hash>` targets an older snapshot.

## What gets signed

The exact strings are in `agent.mjs` and in the backend's `AuthorizationGate` and `SnapshotService`. Lines are joined with `\n`, in UTF-8, with no trailing newline. The signature is base64url without padding.

```
limely-attempt-v1
mandateId=<uuid>
snapshotId=<uuid>
snapshotHash=<64 hex>
amountPaise=<integer>
currency=INR
nonce=<16-64 of A-Za-z0-9_->
timestamp=<unix seconds>
```
