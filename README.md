# Relay Server

Spring Boot API for **Relay**, a digital product assistant that turns sources into sellable products (build → publish → distribute → promote) and supports creator partnerships.

## Stack

- Java 21
- Spring Boot 4.1
- Spring Web MVC, Data JPA, Data JDBC, Validation, Security, Actuator
- JWT (jjwt), OpenAPI / Swagger
- PostgreSQL (Neon)
- Lombok
- Maven Wrapper (`mvnw`)

## Requirements

- JDK 21+
- A Neon / PostgreSQL database

## Configuration

Copy `.env.example` to `.env` and fill in values (do not commit `.env`):

| Variable | Purpose |
|----------|---------|
| `SERVER_PORT` | HTTP port for server (default: `8080`) |
| `DATABASE_URL` | Neon-style Postgres URL |
| `SPRING_DATASOURCE_URL` | JDBC URL (`jdbc:postgresql://…`) |
| `SPRING_DATASOURCE_USERNAME` | DB user |
| `SPRING_DATASOURCE_PASSWORD` | DB password |
| `JWT_SECRET` | HMAC secret for access/refresh tokens |
| `JWT_EXPIRATION_MS` | Access token TTL (default 1 day) |
| `JWT_REFRESH_EXPIRATION_MS` | Refresh token TTL (default 7 days) |
| `GOOGLE_OAUTH_CLIENT_IDS` | Comma-separated Google OAuth client IDs (audiences) |

`application.properties` reads the server port and Spring datasource vars:

```properties
server.port=${SERVER_PORT:8080}
spring.datasource.url=${SPRING_DATASOURCE_URL}
spring.datasource.username=${SPRING_DATASOURCE_USERNAME}
spring.datasource.password=${SPRING_DATASOURCE_PASSWORD}
```

Export those variables in your shell or IDE run configuration before starting (Spring Boot does not load `.env` automatically).

Schema is managed with `spring.jpa.hibernate.ddl-auto=update`.

## Gmail integration

Multi-account Gmail via Google OAuth 2.0 and the Gmail API. No Google Cloud Pub/Sub or Cloud KMS is used; mailboxes are synced by a Quartz job using the Gmail History API, and tokens are encrypted in-app with AES-256-GCM.

| Variable | Purpose |
|----------|---------|
| `RELAY_TOKEN_ENCRYPTION_KEY` | Base64 of exactly 32 random bytes (required to connect Gmail) |
| `RELAY_TOKEN_ENCRYPTION_KEY_VERSION` | Version stamped on new ciphertext (default `1`) |
| `RELAY_TOKEN_ENCRYPTION_PREVIOUS_KEY` / `_VERSION` | Old key kept only to decrypt during rotation |
| `GMAIL_OAUTH_CLIENT_ID` / `GMAIL_OAUTH_CLIENT_SECRET` / `GMAIL_OAUTH_REDIRECT_URI` | Google OAuth web client |
| `GMAIL_FRONTEND_REDIRECT_BASE` | Where the OAuth callback redirects the browser |
| `GMAIL_SCHEDULING_ENABLED` | Enable History sync + follow-up schedulers (default `true`) |
| `RELAY_JOBS_ENABLED` | `false` stops every background job on this server (default `true`). Times are in `relay_scheduled_job` and change through `/api/admin/jobs` |
| `RELAY_JOBS_TIMEZONE` | Timezone the job times are read in (default `Asia/Bangkok`) |
| `GMAIL_SYNC_LEASE_SECONDS` | Per-mailbox DB lease so instances never sync the same mailbox concurrently |

Endpoints: `GET /api/gmail/mailboxes`, `GET /api/gmail/mailboxes/{id}`, `POST /api/gmail/oauth/start`, `GET /api/gmail/oauth/callback`, `POST /api/gmail/oauth/complete`, `DELETE /api/gmail/mailboxes/{id}`.

Details: [docs/token-encryption.md](docs/token-encryption.md) (key generation, backup, rotation) and [docs/gmail-history-sync.md](docs/gmail-history-sync.md).

## YouTube caption & audio ingestion

- Relay only indexes actual YouTube captions or audio transcripts as YouTube source passages. Video titles are kept as citation/label metadata, and descriptions are never indexed as teaching passages.
- YouTube captions remain eligible regardless of video length. When captions are missing or shorter than 500 words, Relay falls back to `relay-video-link-service` + Gemini audio transcription with source-specific limits (hard max 60 minutes / `3600s`):
  - **Single YouTube video links:** up to **60 minutes** (`RELAY_YOUTUBE_SINGLE_VIDEO_MAX_DURATION_SECONDS=3600`).
  - **YouTube channel videos** (up to 30 videos checked): up to **30 minutes per video** (`RELAY_YOUTUBE_CHANNEL_VIDEO_MAX_DURATION_SECONDS=1800`).
  - **Uploaded audio/video files:** up to **60 minutes** (`RELAY_FFMPEG_MAX_DURATION_SECONDS=3600`).
- Extracted audio duration is verified via sidecar metadata / FFmpeg probe before transcription (as an enforcement check on the audio actually transcribed). Over-limit or unverifiable-duration videos are skipped without trimming and reported for transcript or trimmed-file upload recovery.
- **Rollout order:** Update and restart `relay-video-link-service` with `VIDEO_LINK_MAX_DURATION_SECONDS=3600` first, then update and restart `relay-server` (replacing any older explicit `1800`/`2700` overrides with `3600` where 1-hour support is wanted).
- Coverage is persisted per source (`Videos with text: N / M`, `YouTube captions: C · Audio transcribed: T`) and missing videos are surfaced with file-upload recovery guidance (`.mp3`, `.mp4`, `.srt`, `.txt`).
- Existing passages created before this change keep `content_origin = NULL` and legacy YouTube sources keep `youtube_coverage_json = NULL` rather than being relabeled; users on Step 1 can deliberately rebuild them via `POST /api/products/{id}/sources/reingest` ("Re-read sources").

## Instagram source coverage

- Instagram sources read public profile bios, public post-page Open Graph captions (which may be partial), and Yahoo search snippet fallbacks. Private accounts cannot be read, and reels are not audio-transcribed.
- Only usable post-page captions are counted in `instagram_post_captions_count` (`Instagram post-page captions read`); search snippets and profile bio passages are excluded from that count even when indexed.
- Overall Instagram coverage (`complete`, `partial`, or `unknown` for legacy rows) is returned independently of `RelaySourceProfile` so it renders accurately at the quality gate and after continuing. When indexed content is Instagram-only, Relay always displays deterministic guidance alongside any supplemental LLM advice.

## Market research (Apify)

- Profitable-pocket Google Search and Google Trends lookups run through Apify's official actors (`apify~google-search-scraper` and `apify~google-trends-scraper`) using the shared `APIFY_TOKEN` (also used by the Etsy Apify fallback `themineworks~etsy-search-scraper`).
- `RELAY_MARKET_GOOGLE_PROVIDER` and `SERPAPI_API_KEY` have been removed. There is no fallback to SerpAPI or Playwright for Google Search / Google Trends (Playwright remains used for WEB sources, Instagram, and creator scouting).
- Actor runs are billed on the configured Apify account (including actor-start and add-on charges; exact rates depend on the Apify plan). Optional paid search add-ons (`aiMode`, `includeIcons`, `saveHtml`, `saveHtmlToKeyValueStore`, `includeUnfilteredResults`) are disabled.
- **Before deploying / enabling in production:** confirm that the configured `APIFY_TOKEN` has access to both `apify/google-search-scraper` and `apify/google-trends-scraper`, sufficient credits/billing, and adequate concurrency/rate limits. If access or credits are missing, Relay surfaces the honest unavailable provider state rather than fabricating metrics.

## Whop publishing & buyer delivery

- Pre-publish Whop listing drafts persist per owned product (`GET`/`PUT /api/whop/products/{id}/draft`), AI suggestions are explicitly user-triggered (`POST /api/products/{id}/listing-draft`), and affiliate commission defaults to `0%` (explicitly disabled on Whop).
- Buyer file downloads require Whop OAuth 2.1 + PKCE sign-in and server-side entitlement verification (`GET /api/v1/users/{id}/access/{resource_id}`). Legacy `/api/public/deliveries/{token}` links route existing buyers through sign-in recovery instead of serving files directly.
- Details, required OAuth/API permissions, known limitations, and the client demo checklist: [docs/whop-publishing.md](docs/whop-publishing.md).

## Promote (Higgsfield Shorts, pins & scheduling)

- Promo Shorts are grounded in the product's cover + up to 3 representative interior pages (`PromoteMediaSelector`), enforce the first-video approval gate (`start` → `GATE` → `approve` remaining 9 → `schedule`), and only expose playable `https://` URLs.
- Pinterest pin graphics (`IMAGE` promo assets, 40 vertical 2:3 PNGs) are generated when Pinterest is turned on in Distribute (or via `POST /api/products/{id}/promote/pins/generate`).
- Scheduled posting (`PromoteScheduleWorker`) uses partial-failure retry semantics: successful platforms are kept and never duplicated; failed platforms retry on later ticks.
- Details, credential format, and troubleshooting checklist: [docs/promote-higgsfield.md](docs/promote-higgsfield.md).

## Deploy (GCP VM)

See [docs/deploy-gcp.md](docs/deploy-gcp.md) for JAR + GitHub Actions SSH deploy (Tobu-style).  
VM example: `35.185.177.9` — put the SSH **private** key in GitHub secret `GCP_VM_SSH_KEY`, never in chat.

## Run

```bash
./mvnw spring-boot:run
```

Windows (loads `.env` automatically):

```cmd
.\run.bat
```

Or manually:

```powershell
.\mvnw.cmd spring-boot:run
```

Compile only:

```bash
./mvnw -DskipTests compile
```

## Package layout

```
com.expnai.relay
├── RelayApplication
├── common
│   ├── persistence      # MasterEntity, BaseRepository, AuditUserContext
│   └── specification    # MasterEntitySpecifications
└── domain
    ├── entity           # JPA models
    ├── enums            # Domain enums + AttributeConverters
    └── repository       # Empty Spring Data repositories
```

### Persistence bases

Entities extend `MasterEntity` (soft-delete via `is_enable`, audit timestamps / user ids).  
Repositories extend `BaseRepository<T>` (`JpaRepository` + `JpaSpecificationExecutor`).  
`AuditUserContext` supplies optional `created_by` / `updated_by` during persist/update.

### Domain entities

Aligned with the Relay product data model:

| Area | Entities |
|------|----------|
| Account | `RelayUser`, `RelaySubscription`, `RelayServiceConnection` |
| Build | `RelayProduct`, `RelaySource`, `RelayPassage`, `RelaySourceProfile`, `RelayPocket`, `RelaySection`, `RelayCitation`, `RelayBrand`, `RelayProductFile`, `RelayThreadMessage` |
| Publish | `RelayListing`, `RelayWhopProduct`, `RelayOrder` |
| Distribute / promote | `RelayChannel`, `RelayBatch`, `RelayMetric`, `RelayPromoAsset` |
| Partners | `RelayProspect`, `RelayOutreachTemplate`, `RelayOutreachMessage`, `RelayReply`, `RelayPartnership`, `RelaySuppression` |
| Ops | `RelayAuditEvent` |

Each entity has a matching empty `*Repository` interface under `domain.repository`.


## Accounts API

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| POST | `/api/auth/signup/request-otp` | public | Email signup OTP (generic success; no enumeration) |
| POST | `/api/auth/signup/verify-otp` | public | Check signup OTP before password step |
| POST | `/api/auth/signup` | public | Create account with OTP + JWT (no trial) |
| POST | `/api/auth/login` | public | Login |
| POST | `/api/auth/google` | public | Google Sign-In (ID token) |
| POST | `/api/auth/refresh-token` | public | Refresh tokens |
| GET | `/api/auth/me` | JWT | Current user + subscription summary |
| PUT | `/api/auth/profile` | JWT | Update name |
| GET/POST/DELETE | `/api/auth/sessions`, `/logout`, `/logout-all` | JWT | Session management |
| GET | `/api/subscription/plans` | public | 6-month and yearly plans |
| GET | `/api/subscription/providers` | public | Enabled payment providers + default (`stripe` / `paddle`) |
| GET | `/api/subscription/me` | JWT | Current subscription |
| POST | `/api/subscription/checkout` | JWT | Create Stripe Embedded or Paddle checkout (`provider` optional override) |
| POST | `/api/subscription/checkout/confirm` | JWT | Confirm paid Stripe session or Paddle `txn_` and activate |
| POST | `/api/subscription/webhooks/stripe` | public | Stripe webhook |
| POST | `/api/subscription/webhooks/paddle` | public | Paddle webhook |
| POST | `/api/subscription/subscribe` | JWT | Dev-only activate when no provider credentials are set |
| POST | `/api/subscription/cancel` | JWT | Cancel at period end |
| POST | `/api/subscription/resume` | JWT | Undo cancel |
| GET | `/api/subscription/history` | JWT | Billing history |
| GET | `/api/subscription/billing-portal` | JWT | Billing notes |

### Payment strategy (Stripe + Paddle)

- Factory: `RELAY_PAYMENT_PROVIDER` (default) + optional `RELAY_PAYMENT_PROVIDERS` allow-list.
- Providers with credentials are enabled automatically when the allow-list is empty.
- Checkout body may include `"provider":"stripe"|"paddle"` so the Connections modal can choose.
- Stripe path (Embedded Checkout) is unchanged. Paddle creates a Billing transaction for the plan price IDs and activates on webhook / confirm.
- Production domains: success/cancel → `https://www.relayguy.com/connections?...`; webhook → `https://portal.relayguy.com/api/subscription/webhooks/paddle`.

Swagger UI: `/swagger-ui.html`

## License

Proprietary — Three Pixel Dev / Expnai.
