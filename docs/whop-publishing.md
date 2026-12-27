# Whop Publishing & Authenticated Buyer Delivery

Relay creates a Whop product and checkout link and redirects buyers to Relay-hosted delivery.
Whop-hosted file delivery and a separate product-page link are not implemented or verified.

## API Version & Credentials

- **REST API:** Whop API v1 (`WHOP_API_BASE_URL=https://api.whop.com/api/v1`, `WHOP_API_VERSION_DATE=2026-11-20`). For sandbox testing, point `WHOP_API_BASE_URL=https://sandbox-api.whop.com/api/v1` and `WHOP_OAUTH_BASE_URL=https://sandbox-api.whop.com/oauth` with sandbox credentials.
- **Seller API Key Permissions:** The connected Whop API key must have permissions for **products** (`POST /products`, `PATCH /products/{id}`), **plans** (`POST /plans`), **files** (`POST /files`, `GET /files/{id}`), **user access checks** (`GET /users/{id}/access/{resource_id}`), and **webhooks** (`POST /webhooks`, `DELETE /webhooks/{id}`).
- **Standalone Buyer OAuth 2.1 (PKCE):** Configure a Whop OAuth App in the Whop Developer Dashboard with redirect URI `<RELAY_PUBLIC_API_URL>/api/public/deliveries/oauth/callback` and set:
  - `WHOP_OAUTH_CLIENT_ID`
  - `WHOP_OAUTH_CLIENT_SECRET` (if required by your Whop app type)
  - `WHOP_OAUTH_REDIRECT_URI` (optional; defaults to `<RELAY_PUBLIC_API_URL>/api/public/deliveries/oauth/callback`)
  - `WHOP_OAUTH_SCOPES=openid profile email`

## Pre-Publish Drafts, Preview & Affiliates

- Opening or revisiting the Publish page loads the persisted pre-publish draft (`GET /api/whop/products/{id}/draft`) and **never** triggers an AI request automatically.
- Clicking **Suggest copy with AI** explicitly calls `POST /api/products/{id}/listing-draft`. If the user has saved or unsaved edits, Relay presents the suggestion for deliberate confirmation rather than overwriting user edits.
- Pre-publish edits persist via `PUT /api/whop/products/{id}/draft`. Post-publish editing is intentionally not enabled once a product is live.
- Publishing requires buyer OAuth (`WHOP_OAUTH_CLIENT_ID` and callback URI) to be configured so buyers can access the Relay delivery page.
- On publish, Relay verifies the selected cover is readable, uploads it and a bounded sample-page PNG into `gallery_images`, and validates that the description plus section titles fit within Whop's 1,500-character limit.
- Affiliate commission defaults to **0%**. Relay explicitly disables global and member affiliates for zero and enables global affiliates for positive rates. It marks the setting as confirmed only when Whop's API response echoes matching status and rate.
- The existing retry and locking logic has unresolved duplicate-creation risks after overlapping requests or interrupted Whop calls. Review incomplete setups before retrying. Connecting a different Whop account does not transfer an existing product.
- The affiliate commission is the exception: `PUT /api/products/{id}/distribute/affiliates/rate` changes it on Whop and in Relay, before or after publishing. Publish and the Affiliates card show the same value.
- Already-live Whop listings are otherwise not retroactively modified by Relay (no post-publish editing). Any legacy live listing with outdated copy, media, or affiliate settings must be updated directly in Whop or via a separately authorized rollout.

## Buyer Delivery Migration & Existing-Buyer Recovery

- File downloads are no longer authorized by the URL token alone. Every download request (`GET /api/public/deliveries/{token}/files/{fileId}`) requires:
  1. A verified Whop buyer identity via OAuth 2.1 + PKCE stored in an `HttpOnly`, `SameSite=Lax`, HMAC-signed session cookie (`relay_whop_buyer`).
  2. A live server-side entitlement check via `GET /api/v1/users/{whopUserId}/access/{externalProductId}` returning `has_access: true`.
- **Legacy links:** Existing `/api/public/deliveries/{token}` links continue to locate the product, but route buyers to the Whop sign-in / recovery page. Existing buyers can sign in with the Whop account used at checkout and regain access without purchasing again.
- **Fail-closed behavior:** If Whop OAuth is not configured on the server, or if Whop's access-check endpoint is unreachable, Relay returns `503 Service Unavailable` with support guidance and never falls back to unauthenticated bearer downloads. Refunds/revoked access return `403 Forbidden`.
- **Mandatory pre-deployment prerequisite:** Do **not** deploy this release to a production environment with existing Whop buyers until `WHOP_OAUTH_CLIENT_ID`, `WHOP_OAUTH_CLIENT_SECRET`, and the Whop Developer Dashboard redirect URI (`<RELAY_PUBLIC_API_URL>/api/public/deliveries/oauth/callback`) are configured and live buyer sign-in + `checkUserAccess` recovery have been verified. Deploying without working OAuth will block existing buyers with `503`.
- **Migration note:** Existing shared delivery links remain a known exposure until this release and Whop OAuth credentials are deployed to production. Any rollout updating external Whop redirects or legacy records requires separate authorization.

## Known Limitations & Unverified Live Behavior

- Validation in this release used **mocked HTTP tests only**; no live Whop sandbox or production requests, purchases, or account changes were executed.
- Real Whop storefront rendering (gallery order, description formatting, affiliate UI readback), live OAuth PKCE callback, live `checkUserAccess` behavior across refunds, and existing-buyer recovery remain **unverified** until a separately authorized sandbox/live end-to-end test is performed.
- Partner revenue-share payouts remain deferred; Relay does not claim creators are paid a partner share.
- Separately confirm authorization before deleting any existing checkout (e.g., the \$17 Pivot Protocol checkout) or modifying the `relay914` account.

## Client Demonstration Checklist (Later Authorized E2E Run)

1. **Pre-flight:** Verify `RELAY_PUBLIC_API_URL`, `WHOP_OAUTH_CLIENT_ID`, `WHOP_OAUTH_CLIENT_SECRET`, and the registered Whop OAuth callback URI are configured on the target environment (sandbox or authorized production).
2. **Publish flow:** Open a finished product's Publish page → confirm **zero** AI requests fire on load → edit title/headline/description/price, confirm affiliate defaults to `0%`, click **Save draft**, reload the page, and confirm edits persist.
3. **Optional AI suggestion:** Click **Suggest copy with AI**, confirm existing edits are not silently overwritten, then approve and click **Approve & Publish to Whop**.
4. **Verify on Whop:** Open the live Whop product page and confirm cover + sample page appear in the gallery, description + included sections match within 1,500 chars, price matches the one-time checkout plan, and affiliate is disabled (0%).
5. **Purchase & authenticated download:** Complete a test purchase on Whop → land on `/api/public/deliveries/{token}` → verify unauthenticated `/files/{id}` returns `401` → click **Sign in with Whop** → verify `has_access: true` unlocks downloads and a file downloads cleanly.
6. **Unauthorized / recovery check:** Sign in with a non-purchasing Whop account → confirm `403` access denied; revisit an earlier delivery URL with the purchasing Whop account → confirm recovery works without a new purchase.
7. **Sales webhook:** Confirm Whop delivers a signed `payment.succeeded` webhook to `/api/webhooks/whop/{token}` and the sale + revenue appear on the product overview in Relay.
