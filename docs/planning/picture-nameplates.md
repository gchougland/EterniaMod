# Picture nameplates: plan (2026-12-16)

Replace the damage number nameplates with the game's own nameplate for the name, plus pictures above it for titles
and the guild sigil. Evidence for every number here is in `HytaleMCP/projects/NameplateBench/RESULTS.md`.


> **Layout chosen with Prowl (2026-12-16).** Top: the fancy rank badge only (Founder, Mod, Streamer and so on).
> Middle: the name with the guild sigil. Bottom: the chosen prefix and suffix joined into one plain line, both in the
> same colour, no picture. See `nameplates/ranked-example.png`.

## Built (2026-12-16, branch `claude/nameplates`, not yet seen in the client)

- **Carrier.** Each player has two invisible anchors riding on them, as before (hidden from the wearer and from anyone
  who can't see the wearer). The name anchor has the name as its game nameplate and the pictures as particles on its
  own model (`Model` built with extra `ModelParticle`s, the way the Founder crown rode before). The title anchor has the
  title line as its game nameplate, in the title's colour. No per viewer packets, no runtime pictures.
- **Badge.** The highest rank held always shows (Gibson, 2026-12-16): staff (Admin, Mod, Builder), then Streamer,
  then Eternal, Founder, Elder, Steward, Settler, Wanderer. Read on the worker with the title snapshot
  (`player_rank` rows in `CollectionService.renderState`, staff from permission groups). A worn rank title also
  stays in the plain line (2026-12-22: staff saw nothing when the picture was not drawn). Prefix and suffix share the line, in the prefix's colour (else the suffix's).
- **Plain line.** The game's own nameplate text, so no pictures for the 600+ title pairs.
- **Sigil.** Five layers (outline, field, pattern, emblem, shading) tinted per guild through `ModelParticle` colour,
  each in 5 widths ("buckets") picked from the name's estimated width. 405 small pictures, about 3 million pixels in
  the effect atlas. Layer order is forced with a small `CameraOffset` per layer.
- **Pictures.** `scripts/nameplates/PlateArt.java` writes the badges, the sigil layers, their effects and
  `Server/EterniaMod/Nameplates/plates.json`. `NameplatePlanTest` fails when a rank or banner choice has no picture.
- **Preview.** `/e admin nameplate` stands a copy of you three blocks ahead wearing your plate for a minute;
  `/e admin nameplate sample` shows a full plate (Founder badge, sigil, title line).
- **Measured in the client (2026-12-22, one screenshot):** letters 0.1225 blocks tall, 0.44 above the anchor.
- **Still to prove in the client:** the badge at its new height, whether the text keeps its size far away, the
  name's letter size and width (`NAME_CAP` in `PlateArt`, the advance table in `NameplatePlan`), that the sigil takes
  the tint and draws its layers in order, and that the effect atlas accepts the sigil pictures.

## What Gibson decided

- The name uses the game's own nameplate, in a colour. The damage number lines go away completely.
- Titles are pictures above the name, with clear backgrounds and no solid plates. Gibson picked look "A" in game:
  gold letters with a dark outline, about 1.4 blocks wide.
- **Titles come in several designs.** Most free titles share one basic design. Rank titles get cooler as the rank
  goes up, with Founder and Eternal special. Titles sold in the shop get their own custom designs later, so the
  design system must allow a one-off design per title.
- **The prefix sits above the name and the suffix below it**, one picture each.
- **The guild shows its own banner sigil to the left of the name**, about as tall as the letters.
- No guild name text: the sigil stands for the guild.
- The title's letters are the same height as the name's.
- Nobody sees their own plates.
- Asset pop-ups are never shown to players.
- Gibson saw no icons in the test. The diamonds beside the title were about 0.04 blocks across, too small to see.
  Ornaments must be drawn big enough to read at 1.4 blocks wide.

## What the tests proved

- A picture plate attached with `SpawnModelParticles` draws in the real client. Its spawner needs:
  - no `TotalParticles`;
  - a long `ParticleLifeSpan`;
  - `MaxConcurrentParticles` 1.

  With `TotalParticles` 1 it drew once and vanished.
- `Nameplate.setColor(Color)` takes any RGB colour, one colour for the whole name.
- **Adding a picture while the server runs** freezes every online player's game for 60 to 200 ms each time.
  - Their client log shows it under `RebuildEntityRenderers` and `SetupFXAtlas`.
  - Batching helps: 20 pictures at once cost about the same as 3 single adds.
- **Pictures shipped in a pack** cost nothing at runtime. Each one is downloaded once per player and cached by its
  hash.
- An outbound packet filter drops every `server.general.assetstore.*` notice.

## Earlier design

The original design (runtime title pictures, sent per viewer) and its build steps were replaced by what is built
above. They are in this file's history before commit c212a1a7.
