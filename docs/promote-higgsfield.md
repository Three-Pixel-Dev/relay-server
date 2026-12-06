# Promote (Higgsfield Shorts, Pin Graphics & Reach Scheduling)

## Higgsfield Credentials & Validation

- **Format:** `KEY_ID:KEY_SECRET` (or legacy `KEY_ID/KEY_SECRET`) from the Higgsfield Console, sent via `Authorization: Key KEY_ID:KEY_SECRET`.
- **Connection probe:** Saving a Higgsfield connection probes `GET https://api.higgsfield.ai/requests/00000000-0000-0000-0000-000000000000/status` (`401`/`403`/`5xx` rejected; `404` confirms valid credentials).
- **Spend estimates:** Displayed before `start` (`~$0.76` for video 1 of `~$7.60` total) and at the first-video gate (`~$6.84` for the remaining 9). `product.spend` is incremented **only** when a Higgsfield render completes with a playable `https://` video URL.

## Grounded Media Strategy

- Before enqueuing generation (`start`, `approve`, `redo`) and inside `PromoteVideoWorker`, `PromoteMediaSelector` selects:
  1. The product's readable **cover image** (`RelayBrand.coverImageKeysJson` + `coverVariant`).
  2. Up to **3 representative interior pages** sampled across the product's `RelaySection`s (preferring rendered `pageGraphicsJson` when available).
- The chosen media summary (e.g., `cover + 3 pages`) and references are persisted in `relay_promo_asset.source_media_json`.
- Prompts enforce 9:16 vertical, ~20s, captions on, and no third-party branding/watermarks. Missing covers or empty sections fail explicitly before calling Higgsfield.

### Signed Provider Media URLs (10-Minute TTL)

- Owner-facing brand routes (`/api/products/{id}/brand/covers/{variant}` and `/api/products/{id}/brand/pages/{sectionId}`) remain owner-authenticated and are never opened publicly.
- Instead, `PromoteMediaSelector` signs short-lived HMAC-SHA256 URLs via `PromoteMediaTokenService` pointing to `GET /api/public/promote/media/{token}` so Higgsfield can fetch the cover and interior page graphics over HTTPS without bearer credentials.
- **Security guarantees & limits:**
  - Exact TTL: **10 minutes** (`600` seconds). Expired, tampered, or malformed tokens return `401 Unauthorized`; missing media files return `404 Not Found`.
  - Token payloads contain only non-secret identifiers (`productId`, `kind` = `cover` | `page`, `targetId`, `expiresAtEpochSeconds`) and are never persisted in `source_media_json`.
  - Responses include `Cache-Control: private, no-store` and `X-Robots-Tag: noindex`.
- **Operational requirement:** `RELAY_PUBLIC_API_URL` must be configured with an `https://` base URL; if missing or non-HTTPS, grounded video generation fails explicitly with an actionable error.

## First-Video Gate & Schedule Invariants

- **`POST /api/products/{id}/promote/start`:** Allowed only when there are no active `VIDEO` promo assets; creates 1 `RUNNING` video that finishes in `GATE`.
- **`POST /api/products/{id}/promote/approve`:** Allowed only when there is **exactly 1** active `VIDEO` asset in `GATE`/`REVIEW`; marks video 1 `DONE` and enqueues the remaining 9.
- **`POST /api/products/{id}/promote/redo`:** Allowed only at the first-video gate with **exactly 1** active asset; soft-deletes it and regenerates video 1.
- **`POST /api/products/{id}/promote/schedule`:** Idempotent when already scheduled; otherwise requires **exactly 10** `DONE` videos with valid playable `https://` URLs and at least one connected Reach account (`youtube`, `tiktok`, or `instagram`).
- **Nothing posts without Schedule:** `PromoteScheduleWorker` only picks up assets with `status = SCHEDULED`, `scheduled_for <= now`, and `posted_at IS NULL`.
- **Partial-failure retry semantics:** Per-platform results are stored in `post_results_json`. Platforms that already succeeded are skipped on later ticks (no duplicate posts); `posted_at` is set only when every connected platform succeeds, so failed platforms retry automatically on subsequent ticks. Captions retain `utm_source=relay&utm_medium=promote&utm_campaign=schedule`.

## Pin Graphics Pipeline

- Turning **Pinterest** on in Distribute (or calling `POST /api/products/{id}/promote/pins/generate`) runs `PromotePinWorker`, generating 40 vertical 2:3 PNG pin graphics (1000×1500) grounded in the product's sections and persisting them as `RelayPromoAssetType.IMAGE` rows with caption metadata.
- Pin readiness (`total`, `ready`, `running`, `status`, and up to 6 preview `samples` served via `GET /api/products/{id}/promote/pins/{assetId}`) is returned on `product.promote.pins` and rendered in the Promote and Distribute UIs.
- **Known limitation:** Pin graphics are rendered deterministically server-side from section text and palette accents; direct Pinterest board publishing continues to follow the Distribute weekly batch workflow.

## Troubleshooting Checklist

1. **Generation fails immediately on `start`:** Verify Higgsfield key (`KEY_ID:KEY_SECRET`) in Connections and confirm the product has a readable cover image in Build → Brand and at least one finished section.
2. **Higgsfield ends with `nsfw` / `canceled` / `timeout` / HTTP 402:** Check the thread note or `promote.lastError`; verify Higgsfield account balance (`402`) or click **Regenerate** at the gate.

## Cinematic Render Engine (In-Process `relay-server` + ElevenLabs) — Pilot & Rollout

Relay runs cinematic promo rendering **in-process inside `relay-server`** (single-project deployment — no separate renderer service or `RELAY_PROMOTE_CINEMATIC_WORKER_URL` required) while preserving all Promote endpoints, first-video gate, and Reach scheduling invariants:

- **Engine rollout toggle (`RELAY_PROMOTE_RENDER_ENGINE`):**
  - `higgsfield` *(default — hard rollback path)*: all 10 videos render via Higgsfield.
  - `cinematic_pilot`: video 1 (first-video gate) renders via the local in-process `LocalCinematicRenderer`; the remaining 9 videos render via Higgsfield.
  - `cinematic`: all 10 videos render via `LocalCinematicRenderer`.
- **Explicit fallback (`RELAY_PROMOTE_CINEMATIC_FALLBACK`):** Defaults to `false` so render failures surface explicitly rather than silently downgrading. Set `true` only if you want automatic fallback to Higgsfield when a local render fails.
- **Local runtime controls & prerequisites:**
  - Requires `ffmpeg` on the `relay-server` host (`RELAY_PROMOTE_CINEMATIC_FFMPEG_BIN=ffmpeg`) and `RELAY_PUBLIC_API_URL` configured with an `https://` base URL (rendered MP4s are served via HMAC-signed `GET /api/public/promote/videos/{productId}/{assetId}/{sig}`).
  - `RELAY_PROMOTE_CINEMATIC_WORK_DIR` (temp staging dir, cleaned deterministically on finish/failure plus a 2-hour stale-dir sweeper), `RELAY_PROMOTE_CINEMATIC_TIMEOUT_SECONDS` (default `180`), `RELAY_PROMOTE_CINEMATIC_MAX_ATTEMPTS` (default `2`), `RELAY_PROMOTE_CINEMATIC_MAX_CONCURRENCY` (default `1` to protect API responsiveness), and optional comma-separated licensed stock B-roll HTTPS URLs in `RELAY_PROMOTE_CINEMATIC_STOCK_BROLL_URLS`.
- **Per-user ElevenLabs voice-over:** Keys are stored per-user in `relay_service_connection` (`service_id = "elevenlabs"`) and decrypted server-side only (never exposed to the frontend). If a user has no ElevenLabs key or synthesis fails (`401`/`402`/`429`/timeout), Relay logs a warning, **continues rendering without voice-over**, and surfaces an explicit note on the completed video.
- **Single-server rollback runbook:** Deploy only `relay-server`. To roll back immediately, set `RELAY_PROMOTE_RENDER_ENGINE=higgsfield` and restart `relay-server`.
3. **Cannot click Schedule:** Confirm all 10 videos are `done` with playable `https://` URLs and at least one of YouTube, TikTok, or Instagram is connected.
4. **Partial platform posting:** Check `relay_promo_asset.post_results_json` for `err:...` entries; reconnect expired OAuth tokens if needed—successful platforms will not be re-posted when the failed platform retries.

> **Verification note:** This implementation phase was validated using mocked Higgsfield and Reach API tests only. No live Higgsfield renders or live YouTube/TikTok/Instagram posts were executed.
