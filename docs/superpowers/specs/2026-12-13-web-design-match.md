# Match the server's web client

**Request (user, 2026-12-13):** use the server's logo as the app icon, and make the app look like
the web client served by `../rust-impl` (colours, player controls and the rest).

**Reference:** `../rust-impl/crates/jf-web` — `styles.css` (tokens at the top), `src/app.rs`
(shell, home, library, details), `src/player.rs` (player), `src/icons.rs` (Material Icons, filled,
24×24 path data). Exact values below come from those files; when in doubt, the files win.

## Goal and non-goals

- **Goal:** someone who uses the web client recognises the app at once: same shell, colours, cards,
  details layout, player controls and icons, adapted to a native window.
- **Non-goals (Ruling, my call):** features the app doesn't have get no placeholder UI —
  favourites page, search, Cast, SyncPlay, Live TV, profile/settings/dashboard menu entries,
  library filters/sort/alphabet picker/shuffle, quality menu, trickplay preview, skip intro,
  cast & crew, "more like this". They can come later as features. App-only features keep a place
  in the same style: Downloads (nav link + round action button) and Sign out (user menu).

## Tokens (`ui/theme`)

| Token | Value |
| --- | --- |
| background | `#101010` |
| paper (cards, menus, login card) | `#202020` |
| elevated | `#1a1a1a` |
| card image placeholder | poster `#1a1d24`, landscape `#1b1f26`, episode `#141820` |
| accent / hover | `#00a4dc` / `#00b5f2` |
| text / muted | `#f0f0f0` / `#a8a8a8` |
| border | white 9% |
| error | `#c62828` (banner: bg 18%, border 50%, text `#fca5a5`) |
| played (mark played) / favourite | `#4ade80` / `#ef5350` |
| radius | 4dp (login card 8, menus 4–6) |

Type (platform font, as the web falls back to -apple-system / Segoe UI / Roboto; no font is
bundled): body 14/1.38; section title 18/500; library title 20/500; detail title 24/600; login
title 22/700; card caption 13 (#eaeaea), sub-caption 12 muted; menu items 13.5.

Icons: Material Icons filled, from the same path data as `icons.rs`, in `AppIcons`.

## Shell

- **Top bar, no sidebar.** 48dp high, `#202020` at 92%, 1dp bottom border white 6%, padding 0 20.
  Left: back button (every route but Home and Login), brand (logo 26 + "Jellyfin Rust" 14/600),
  then nav links (17dp icon + label 13.5/500 at 85% white, padding 6×10, radius 4; hover white on
  8%; active = accent text): one per library (movie / tv / folder icon by collection type), then
  Downloads. Right: avatar, 30dp accent circle with `person`, opening the user menu.
- **User menu:** 220dp, `#202020`, border white 12%, radius 6, items 18dp icon + 13.5 text, padding
  9×14. Entries: Sign out (`logout`). At narrow widths (< 640dp) the nav links leave the bar and
  appear in this menu above a divider (the web hides them with no replacement; the app needs them).
- **Content:** padding 28 sides (12 when narrow), max width 1840, centred.
- **Toast/snackbar:** `#303030`, border white 14%, radius 4, padding 10×16, bottom-right.
- **Loading:** centred spinner, 4dp ring white 16% with an accent arc.

## Login

Card max 400dp, `#202020`, border, radius 8, padding 28, centred. Header: logo 28 + "Jellyfin Rust"
22/700; "Please Sign In" muted 13. Labels above fields (12 muted); fields `#141414`, 1dp `#383838`
border (accent when focused), radius 4, padding 10×12. Server, Username, Password (the app needs
the server field the web doesn't). Error banner above the fields. Full-width accent button "Sign In"
600. Keyboard behaviour (Next/Enter, scrolling above the keyboard) stays as it is.

## Home

Sections in this order, each title 18/500 with section margin 30: **My Media** (264dp 16:9 tiles:
image at 55% brightness, or `#004f6e` with the library icon; library name 26/700 centred),
**Continue Watching** (272dp 16:9), **Next Up** (272dp 16:9, `/Shows/NextUp`), **Recently Added in
<library>** (162dp 2:3). Next Up and Recently Added titles are links with a trailing chevron (to
the library); rows scroll horizontally (gap 14) with 30dp round prev/next arrows on the right that
scroll ~600dp.

**Cards:** image radius 4 with a 1dp white 6% border; badge top-right (22dp accent pill, `check`
when played, else unplayed count); 4dp progress at the bottom (track black 55%, accent fill) when
progress > 0.5%; caption centred under the image (13, one line) and sub-line (12 muted): landscape
"Series" / "S1E3 - Name"; poster year, or "2019 - Present". Hover (desktop): black 42% overlay with
a 48dp round play button (black 65%, 2dp white 85% border, accent on hover) that plays straight
away; clicking elsewhere on the card opens the details. A downloaded item shows the app's download
badge in the same pill style.

## Library

Toolbar: title 20/500 and a count pill (`#2b2b2b`, 12, radius 14). Grid of 162dp posters
(min, growing to fill), gaps 18 rows / 14 columns. Empty: "No items found in this view.".

## Details (movie, series, season, episode)

- **Hero:** backdrop (or primary) at 45% brightness, `center 22%`, gradient to `#101010`; min 300dp.
- **Body:** max 1520, pulled up 195dp so the 245dp poster (radius 4, deep shadow) overlaps the hero;
  poster column 245 + content, gap 32.
- **Ribbon:** `#202020` at 80%, padding 18×24, radius 4: title 24/600 (episode: series link above,
  subtitle "Season 1 - 3. Name" 15), metadata line 12.5 muted (year, runtime, rating tag, star,
  "Ends at 9:41 PM"); on the right 40dp round actions (white 6%, hover 16%): Play/Resume (accent,
  22dp icon), Restart (`replay`), Mark played (`check`, green when played), Favourite (red when set),
  Download (the app's download states), in that order.
- **Below:** overview 14/1.6 `#d8d8d8`, max 840.
- **Series:** no season chips: a "Seasons" row of 165dp posters; a season opens a **season page**
  (same hero/ribbon; Download season in the ribbon) listing episodes: row = 270dp 16:9 thumb (play
  overlay, badge, progress), "3. Title" 15/500, metadata 12.5 muted, overview 12.5 `#b8b8b8`, and
  34dp icon buttons on the right (mark played, favourite, download). Rows hover white 6%.
- Screens keep their scroll position when you come back to them (state held in the models).

## Player

- **Top bar:** gradient black 78% → transparent; back (22) + title 15/500 ("Series - S01E02 - Name").
- **Bottom bar:** gradient black 82% → transparent, padding 54/20/18. Seek row: elapsed (13,
  tabular) — track 6dp (8 on hover), played accent, buffered white 50%, rest white 20%, square ends,
  14dp accent thumb — "-remaining". Times m:ss, h:mm:ss from one hour.
- **Controls row:** left: previous (episodes; Restart on movies), rewind **10s**, play/pause (26),
  forward **30s**, next (episodes), "Ends at 9:41 PM" (12.5, white 82%). Right: favourite, subtitles
  (only with subtitle tracks; accent when on), audio (only with more than one track), mute, volume
  slider (96dp, 3dp track), settings (speed, aspect ratio, subtitle offset), fullscreen. 38dp round
  buttons, `#f0f0f0`, hover white 14%, accent when active.
- **Menus:** above the bar on the right, `#121212` at 96%, border white 10%, radius 4, items
  10×18 with a 26dp check column (selected = `check`, label kept), 13.5. Subtitles start with "Off".
- **Spinner** as the shell's (58dp). Error card radius 12 with an accent Retry.
- **Behaviour:** bars and pointer hide after 3s of no activity while playing (not with a menu open
  or the pointer over the bar); clicking the picture closes a menu, else shows hidden bars, else
  toggles play/pause; keys: Space/K play-pause, ←/J back, →/L forward, Shift+N / Shift+P next /
  previous, M mute, F fullscreen, Esc closes a menu, else leaves the player.

## Work split

1. Foundation (tokens, typography, icons) — lead, merged first.
2. Player controls — the player agent, on `feat/player-v2`, after the foundation.
3. Shell and login — lead, after player and downloads merge.
4. Home, Library, Details, season page, card component, scroll state — a second agent, after the
   merges, on top of the foundation.

Each part: UI tests for what it changes, the fresh-agent review loop, on-screen check against the
web client side by side.
