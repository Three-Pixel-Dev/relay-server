# Affiliate creators: list, own links, clicks and sales

**Why:** the seller wants many people to sell the product and wants to see who really does.

## What the seller gets
- **Turn on** switches the Whop programme on and, when the list is empty, looks for up to 20 creators with the
  Partners search (YouTube and Instagram, public email). Turning off and on keeps the list and does not search again.
- **Card:** three creators, then "See more". The popup has a search box and loads more on scroll.
  Columns: name, email, affiliate link (`***x7Kd` + copy), clicks, sales.
- **Find more** (card and popup) searches again with other words until the list has 20. Creators already in the
  list stay and are not added twice. The button is off while a search runs.
- **Add my own list** (popup, and the card while it has no "See more") adds creators by hand with the Partners form:
  name, email, optional link, CSV or paste. Someone already in the list is not added twice. No limit of 20 here, but
  they count towards the 20 of Find more.
- **Commission %** is edited from the Affiliates card or, once live, the Publish page (1 to 100, 0 is "Turn off").
  Whop is changed first and must not answer with another rate; then the listing, the Whop row and the pitch follow.
- **Get link** (one creator at a time) asks Whop for the creator's account. With an account Whop
  pays the commission. Without one the link is made all the same and the seller pays the commission.
- **Card numbers:** Affiliates = creators whose link was opened, Clicks = all link clicks, Sales = affiliate sales.
- **Approve** looks for up to 20 new creators. **Turn off** stops the programme; old links open the ordinary checkout.

## Approaches
1. **Picked by the owner on 2026-12-27, after trying 2:** every creator gets a link. The seller pays those without Whop.
2. Only creators with a Whop account get a link, so Whop can pay the commission.

Whop has no read-only lookup by email. `POST /affiliates` is the only check and it enrols the person, so it runs
when the seller presses Get link, never for the whole list.

## How it is built
- `relay_affiliate_creator` table, not channel settings: turning on rewrites the settings.
- `GET /api/go/a/{token}` counts the click and opens the creator's own Whop checkout, made with `affiliate_code`
  (Whop username) and metadata `relay_channel` + `relay_creator`. Sales are matched by that metadata.
- `relay_order.affiliate_creator_id` (nullable) holds the creator.

## To confirm in a Whop sandbox before release
- What `POST /affiliates` does with an email that has no account (error, new account or invitation email).
- That an affiliate without an override earns the product's global rate through `affiliate_code`.
