# Eternia website checkout and Crown delivery

The website uses Tebex Headless for its catalog and baskets, and Tebex.js for secure payment. Players browse on `https://eternia-hytale.com/store`; a separately designed Tebex storefront is unnecessary. A configured and approved Tebex project is still required. No payment card data enters Eternia.

## The four configured packages

The Founder rank is a separate one time package (ID `7833702`). In the Tebex Creator Panel, configure its global purchase limit to 50 across the lifetime of the package and lock quantity to one. Keep the original package ID so earlier purchases count. Tebex controls availability at payment, including purchases through existing baskets. The website displays the total allocation, not a count of remaining purchases.

Founder buyers can sign in with Hytale on the website before their first server visit. Configure the Founder delivery command to run while the buyer is offline. After the signed payment and matching console receipt arrive, Eternia records ownership against the verified profile UUID. First login grants the rank and rewards.

These IDs and prices were read from Eternia's live public Headless catalog. The website always reads current prices from Tebex rather than hardcoding this table.

Beta Crown packs, matching the team price chart (December 17, 2026). Bonus Crowns are included in the delivered total.

| Crowns | Bonus | Crowns delivered | USD price |
| --- | --- | --- | --- |
| 500 | 0% | 500 | $5 |
| 1,500 | 5% (75) | 1,575 | $15 |
| 2,500 | 7.5% (188) | 2,688 | $25 |
| 5,000 | 10% (500) | 5,500 | $50 |
| 10,000 | 12.5% (1,250) | 11,250 | $100 |

`website/config/tebex-crowns.json` holds each pack's Tebex package ID, revision, delivered `crowns` and optional `bonus` (shown on the card as "Includes N bonus Crowns"). The 500 pack is the original Pouch of Crowns package 7704919. The alpha packs 7704922 (1,100), 7704924 (2,300) and 7704925 (6,000) are retired: keep their `Products/` files on the game server so any old receipt still delivers, but disable them in Tebex.

Website mappings live in `website/config/tebex-crowns.json`. Once published, a game product revision is immutable. To change a Crown amount, create a new revision and update the website mapping and server mapping together. Preserve old product definitions for existing receipts. Name and price come from the provider; the configured Crown total must match the game's active permanent currency benefit before checkout can begin.

## 1. Prepare the website on Railway

To release a new Founder perk, fill the existing empty slot in the bundled `Server/EterniaMod/Ranks/rewards.json`, or add a new slot with a unique, permanent ID. Keep the IDs of previously delivered slots. After the updated game build starts, login checks the player's paid rank and issues each missing reward once. Spending or placing an existing reward does not make its slot eligible again.

To sell Crown packs to every signed in player, set `TEBEX_PUBLIC_CROWN_SALES=true` on the website service. It needs `TEBEX_PRIVATE_KEY` and a connected game bridge, and it opens only Crown packs: ranks follow their own switch below. Each pack also needs its `Products/` file on the game server, or the website refuses that pack with "Delivery for this package is not ready yet."

For public rank sales, set `TEBEX_PUBLIC_RANK_SALES=true` on the website service. It opens every rank: Founder, the four ladder ranks with their upgrades, and the Eternal subscription. Each rank also needs its `Products/` file on the game server, or the website refuses it with "Delivery for this rank is not ready yet." To go back to selling Founder only, set `TEBEX_FOUNDER_ONLY=true` on the website service. The game bridge must report beta reset support and the matching product revision before the website will start or resume a public rank checkout. The Crown checkout switches can stay at their current values. Stage the updated game jar for the planned restart and verify the public rank cards after both services are updated.

Deploy the updated `website/` application with its `config/` directory. Keep the existing PostgreSQL, session, Hytale OAuth, domain and renderer settings.

Add to the **website service**, not the PostgreSQL service:

```dotenv
TEBEX_PUBLIC_TOKEN=14mrr-8a755b8dabb29159454c076ab9d88208e0528bb6
TEBEX_CHECKOUT_ENABLED=false
TEBEX_CHECKOUT_ADMIN_ONLY=true
```

The public token is intentionally shareable. The catalog should appear at `/store` while payment buttons remain closed. Also set `TEBEX_PRIVATE_KEY` to the private API credential paired with this public token, only in Railway's website service. Find the pair on the project's [Tebex API keys page](https://creator.tebex.io/developers/api-keys). Eternia's store requires Basic authentication to create baskets even though the public catalog loads without it. Never put the private key in browser scripts. The Headless private key, game server key, and webhook signing secret are three different credentials.

Verified on October 29, 2026: an empty diagnostic basket request using only the public token returned HTTP 422 with `Basic auth credentials are required`. The website already sends Basic authentication when `TEBEX_PRIVATE_KEY` is configured. Apply that variable and redeploy before retrying checkout. A successful catalog response, mapped packages and a ready game connection do not verify the private API credential. If the same failure remains with the variable configured, verify that the credential belongs to this Tebex project and inspect the provider rejection before changing other basket fields. No package was added or payment made during this diagnostic check.

An HTTP 422 alone does not establish why a deployed request failed. The unauthenticated diagnostic above does not prove that a deployed request omitted authentication. Failed requests now log `authConfigured` (whether an Authorization header was sent), plus Tebex's `title`, `detail` and `code` when a small JSON error response is available. Known credentials and request values are redacted; raw bodies and exceptions are not logged. Retry once after deployment and use that explanation to choose the next fix. `authConfigured: true` confirms a header was sent, not that Tebex accepted the credential.

Hytale OAuth must work before checkout. `PUBLIC_BASE_URL` should be `https://eternia-hytale.com`, with the approved callback `https://eternia-hytale.com/auth/callback`. Sign in through Hytale, and join the live game server once to create your game account. A username in `ADMIN_HYTALE_USERNAMES` (or a UUID in `ADMIN_HYTALE_UUIDS`) allows that profile to open `/admin/commerce`. This page shows package IDs, amounts and connection checks. Its status is not proof of successful payment delivery.

Use one website replica for now. Session state persists in PostgreSQL, while checkout preparation locks are process local. A timeout retries the same stored basket and inspects its packages before adding again. Do not scale checkout across multiple replicas until basket preparation has a shared lock.

### Eternal subscription acceptance before a future release

Use Tebex test mode for a recurring payment rehearsal before opening Eternal. Verify that the first payment grants one guild plot voucher. Ending the subscription before three paid months withdraws the unused voucher. If the guild already used it, the plot is packed and placing it again costs a guild plot voucher or guild Crowns. After three paid months the voucher becomes permanent. A repeat notification for an existing payment must not count as another month.

The game tests these rules in `EternalGuildPlotTrialTest`. A provider rehearsal also needs to verify the real recurring payment and cancellation callbacks. Do this rehearsal, and turn on the recurring payment events for the Tebex webhook, before public sales include Eternal.

## 2. Connect the website to Sparked Host

The PostgreSQL connection does not provide the website's game API connection. Eternia needs an **additional TCP port** for its HTTP bridge and an **HTTPS reverse proxy** to that port.

First try Sparked's Apollo panel:

1. Select your Hytale server and open **Configuration → Network** (sometimes shown simply as **Network**).
2. Click **Create allocation**. Copy the new port number into `ETERNIA_BRIDGE_PORT`. Leave the existing primary game port unchanged.
3. Sparked's reverse proxy guide shows an **anchor icon** beside an allocated port. Use the new port's icon to configure a domain or a supplied subdomain. Confirm that the resulting endpoint supports HTTPS before setting `GAME_BRIDGE_URL`.

Sparked documents these controls for its Apollo panel using Minecraft examples. If your Hytale service has no allocation button, has reached its allocation limit, or does not offer an HTTPS proxy, contact support: “I need one additional TCP allocation for an HTTP API inside my Hytale server container, plus an HTTPS reverse proxy to that port. Can you enable these for my service?”

See [Sparked's additional port instructions](https://help.sparkedhost.com/en/article/how-to-forward-ports-for-a-minecraft-server-1wwng49/) and [reverse proxy instructions](https://help.sparkedhost.com/en/article/how-to-create-a-reverse-proxy-126blpo/). Do not reuse Hytale's game port. The public endpoint must use HTTPS; do not expose bearer credentials over public HTTP.

On Sparked Host, set these environment variables or the matching entries in `mods/Hexvane_EterniaMod/eternia-server.properties`:

| Setting | Value |
| --- | --- |
| `ETERNIA_BRIDGE_ADDRESS` | `0.0.0.0` inside the hosting container |
| `ETERNIA_BRIDGE_PORT` | The additional TCP port Sparked actually allocates |
| `ETERNIA_BRIDGE_TOKEN` | A new random secret of at least 32 characters |
| `ETERNIA_WEBSITE_URL` | `https://eternia-hytale.com` |

In Railway's website service, set `GAME_BRIDGE_URL` to the actual HTTPS bridge address, with no `/v1` suffix, and set `GAME_BRIDGE_TOKEN` to exactly the same random secret. For example, `https://bridge.eternia-hytale.com` is a proposed hostname, not an address this implementation has provisioned. The proxy must preserve `Authorization`, `X-Signature`, request bodies and paths, and must not add browser login challenges to API requests.

## 3. Connect Tebex to the game server

Install the official Tebex Hytale plugin in the server's `mods/` directory and restart. In Tebex, open **Integrations → Game Servers**, create or select the Hytale game server, then copy its private server key. Enter in the **server console**:

```text
tebex secret YOUR_PRIVATE_GAME_SERVER_KEY
tebex info
```

Replace the placeholder privately in the console. This is not the Headless Public Token. [Official Hytale plugin setup](https://docs.tebex.io/creators/tebex-control-panel/game-servers/hytale)

For each of the four Crown packages, choose **Game Server Commands**, select that Hytale server, and add this initial console command exactly, without a leading slash:

```text
eternia-tebex {transaction} {packageId} {id} {purchaseQuantity}
```

The braces are Tebex variables; leave them unchanged. Set delivery to work while the player is offline because the command updates their stored account. These packages use **Only charge the customer once** and **Never remove the package**. No recurring or removal command is needed for Crown packs. Disable gifting for Crown packages and disable quantity changes for a consistent one-pack checkout. The website adds quantity one; the delivery code also safely handles a provider-confirmed purchase quantity.

## 4. Set up signed payment callbacks and the product files

In Tebex's webhook settings, use:

```text
https://eternia-hytale.com/webhooks/tebex
```

Copy the webhook signing secret into **Sparked Host** as `ETERNIA_TEBEX_WEBHOOK_SECRET`. This is neither the game server key nor the Headless private key. The website relays the unchanged signed request to the game server and does not need the signing secret.

Generate the ready-made files from the repository:

```powershell
cd website
npm run tebex:export
```

Output: `build/tebex-setup/` in the repository root.

1. Stop the game server and back up its current plugin data.
2. Configure the bridge token and webhook secret **before** copying nonempty package mappings. Startup deliberately rejects mapped purchases without those settings.
3. Upload the new `build/libs/EterniaMod-1.0.0.jar` to the server's `mods/` directory, replacing the previous Eternia jar. This build adds the private Crown delivery status endpoint used by the website.
4. Merge the four generated `Products/` files into `mods/Hexvane_EterniaMod/Products/`.
5. Merge the generated `tebex-packages.json` into `mods/Hexvane_EterniaMod/tebex-packages.json`. If the current file is `{}`, replace it. Preserve any other package mappings.
6. Restart the server, then retry Tebex's webhook validation. The endpoint echoes the signed validation event's ID.

Enable `payment.completed`, `payment.refunded`, `payment.dispute.opened` and `payment.dispute.lost` events. Subscription events are only needed when adding subscription products later. There are no `store-offers.json` changes required for this Headless Crown store; it uses active fulfillment mappings instead of static payment links.

## 5. Test without charging money

Keep the Tebex store private during testing, as Tebex requires for Test Mode. Turn on **Test Mode** under **Settings → Checkout** first. Keep Railway's `TEBEX_CHECKOUT_ADMIN_ONLY=true`, then set `TEBEX_CHECKOUT_ENABLED=true` and redeploy to allow checkout only for your configured administrator profiles. Do not open real payments until delivery has been verified. When testing is finished, turn off Tebex Test Mode before setting `TEBEX_CHECKOUT_ADMIN_ONLY=false` to open purchases to all signed-in players.

1. Join Eternia with your real Hytale profile, then sign in to the website with the same profile.
2. Check `/admin/commerce`: all four Crown deliveries should be configured.
3. Open `/store`, choose the smallest pack and complete a **Tebex Test Mode payment**.
4. Verify both the signed payment callback and the console command arrive. Each alone intentionally grants nothing.
5. Confirm the website and game balance each increase by 500. Refreshing the return page must not add more Crowns.
6. Retry provider delivery for that same transaction and confirm the balance stays unchanged. Confirm refund handling in the provider's supported test flow before real purchases.
7. Check the remaining three packages against their expected quantities. Clear or restore the isolated test account's test grants before using it for real play.

**Use Test Mode checkout, not Manual Payments, for the full test.** Tebex documents that Test Mode payments send webhooks, while Manual Payments do not. A manual payment can test console dispatch but cannot satisfy Eternia's two-part verification. [Tebex package testing](https://docs.tebex.io/creators/tebex-control-panel/how-to-create-packages/how-to-test-a-package)

Tebex's webhook `products[].username.id` can be a provider identifier even when it looks like a UUID. For website purchases, the adapter reads `subject.custom.eternia_profile_uuid` from the signature-verified webhook. The website sets this value from the authenticated Hytale session. The product's provider ID must match the customer's provider ID, so the buyer's profile cannot redirect a gifted product. Delivery still requires the independently recorded console command to agree on transaction, package, Hytale UUID, quantity and product revision. An unsigned browser callback or custom field alone cannot grant Crowns. Older receipts without the profile field retain the direct game UUID path.

### Recover a purchase recorded with the old provider identity

After installing the updated Eternia jar and restarting the game server, open the completed test payment in Tebex, open its **Payment Completed** webhook, and select **Retry Webhook**. Use the existing payment; no new purchase or command resend is required when its console command has already been recorded.

On this signed replay, the adapter can repair an old pending receipt only when its previous recipient equals the provider ID in that same webhook, every other receipt field is unchanged, and the saved console command agrees with the corrected receipt. The old recipient must not be an existing game account. A receipt with any purchase record, completion, review, refund or prior identity repair cannot be redirected. The repair is recorded in `tebex_identity_repair` and normal delivery remains idempotent. If these checks fail, the webhook returns a review response instead of changing the purchase. Repeating a successful replay cannot grant more Crowns.

The October 29 test purchase reached both the webhook and console, but the old parser recorded the provider ID as the game UUID. Its 500 Crowns require the signed replay above after deployment; `tebex forcecheck` alone cannot repair the stored receipt.

Local tests and preview commands:

```text
npm test
node scripts/tebex-preview.js
```

The browser preview intercepts checkout responses and uses a fake Tebex.js adapter. It never creates a real basket or makes a payment. `LOCAL_FIXTURES=true` can display the real public catalog when the public token is configured, but cannot open real checkout. For genuine provider testing locally, use real Hytale OAuth with the approved localhost callback, local PostgreSQL, and an HTTPS webhook tunnel into the local website; keep the test game, accounts and bridge separate from production.

## Implementation boundaries

The website creates baskets server side, with the verified Hytale session identity, buyer address, a fixed return URL, one allowlisted package and quantity one. Tebex may require an additional Hytale authorization step. The continuation has a session-bound nonce and rechecks the selected profile. Baskets are owned by the session and reused for retries for up to 30 minutes. Choosing a package automatically replaces a basket that Tebex confirms is complete, or starts a basket for a different package. No manual checkout reset is needed. Provider read failures preserve the existing basket, and ambiguous package additions are retried against that same basket. The payment completion event hides the finished review; it does not clear server state or grant Crowns.

The buyer address comes from `website/server/client-address.js`. The site sits behind Cloudflare and Railway, so `req.ip` can be a Cloudflare address shared by many buyers. In that case the server uses Cloudflare's `CF-Connecting-IP` header. If neither gives a buyer address, the log says `Buyer address unavailable`. Update the Cloudflare ranges in that file if Cloudflare changes them.

Creator codes: the checkout review has an optional creator code box. The server applies the code to the basket with the Headless `creator-codes` endpoint, shows it from the basket's `creator_code`, and carries the code to the player's next basket in the same session. Codes and each creator's share are made in the Tebex creator panel, which needs the code and the creator's Tebex Wallet Reference. Tebex pays the creator's wallet and adds a 1% fee to payments that use a code. On a subscription the share applies only to the first payment.

Tebex.js uses the official `https://js.tebex.io/v/1.js` script, dark colors matching the site, and a user-initiated launch. An HTTPS provider checkout link remains available if the script is blocked. The payment-complete browser event and return query parameters display information only. They cannot credit Crowns. Fulfillment remains the existing durable join of the signed webhook and the matching console command, with replay protection and refund accounting.

The catalog is cached for 30 seconds; final basket prices come from Tebex. Provider requests have a timeout and a response size limit, and private keys never enter browser responses. The game endpoint `/v1/store/crowns` exposes only active mapped, one-off, permanent Crown products to the authenticated website bridge. No currency write endpoint has been added.

Public catalog lookup, local automated checks and browser previews are distinct from live acceptance. This implementation does not provision Sparked ports, deploy Railway, approve OAuth, activate the Tebex store or complete an authenticated provider test payment on your behalf.

Validated locally on September 29, 2026: all 224 game tests and 19 website tests passed with the isolated PostgreSQL databases, with no skipped tests. The release jar passed packaging checks and loaded in Hytale's startup validation with all four generated product files. The real public catalog returned all four expected packages. Desktop and mobile browser checks covered purchase review, mocked Tebex.js launch, checkout reset, blocked script fallback, closed purchases and admin package IDs. Actual Hytale authorization through Tebex and a complete provider Test Mode payment remain hosted acceptance steps.

References: [Headless basket creation](https://docs.tebex.io/developers/headless-api/guides/baskets/create-a-basket), [Tebex.js checkout](https://docs.tebex.io/developers/tebex.js/checkout), [fulfillment and refunds](commerce-and-activities.md).
