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
- **Badge.** A rank title (`rank_*`) worn as the prefix shows as its badge above the name and leaves the plain line.
  Other prefixes and the suffix share the line, in the prefix's colour (else the suffix's). A player who wears a
  non rank prefix shows no badge: only one prefix slot exists today.
- **Plain line.** The game's own nameplate text, so no pictures for the 600+ title pairs.
- **Sigil.** Five layers (outline, field, pattern, emblem, shading) tinted per guild through `ModelParticle` colour,
  each in 5 widths ("buckets") picked from the name's estimated width. 405 small pictures, about 3 million pixels in
  the effect atlas. Layer order is forced with a small `CameraOffset` per layer.
- **Pictures.** `scripts/nameplates/PlateArt.java` writes the badges, the sigil layers, their effects and
  `Server/EterniaMod/Nameplates/plates.json`. `NameplatePlanTest` fails when a rank or banner choice has no picture.
- **Preview.** `/e admin nameplate` stands a copy of you three blocks ahead wearing your plate for a minute;
  `/e admin nameplate sample` shows a full plate (Founder badge, sigil, title line).
- **Still to prove in the client:** the heights (`NAME_ANCHOR`, `LINE_GAP`, `TEXT_LIFT` in `NameplateRuntime`), the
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

## Design

### Name
- Set `Nameplate` text to the username and `setColor` to the worn title's colour (`TitleColors.forWorn`, white when
  none). This is the same colour the damage number name uses today.
- Re-apply the text and colour when the look changes, and when the engine rewrites the text (it does on display name
  changes, which is why `hideGameNameplate` exists now).

### Title pictures, made when the mod is built
- Titles are fixed data: 54 files in `Server/EterniaMod/Collections` (15 prefix, 39 suffix).
- A Gradle task draws them into the mod's own pack with fonts bundled in the repo.
  - The game host then never needs Java2D or system fonts.
  - ChatHeadsNametags has a "no fonts on this server" fallback for exactly that failure.
- Each picture is cropped to its contents.
- Each picture gets one spawner and one system, written with the settings proven above.

### Title designs
- Each title names a design in its collection file (`"plate": "basic"`, for example). A missing one means `basic`.
- A shop title can name its own design, or ship a hand-made picture instead.
- Proposed ladder, to be drawn as a concept sheet for Gibson before it is built:

| Design | Titles | Look |
| --- | --- | --- |
| basic | every free title | the title's colour with a dark outline and a thin line under it |
| wanderer | Wanderer | basic plus small leaf ornaments on each side |
| settler | Settler | metal gradient letters with star ornaments |
| steward | Steward | metal letters with wings either side |
| elder | Elder | wings and a soft glow behind the letters |
| eternal | Eternal | a glowing cosmic gradient with stars that drift around it (a second, animated particle) |
| founder | Founder | gold with a crown above and a slow shimmer (the crown is kept, redrawn to match) |
| staff | Admin, Mod, Builder | a shield badge in the staff colour beside the letters |
| streamer | Streamer | its own colour and badge |

- Animated parts are extra particles on the same plate, so they need no new picture at runtime. Each has to pass
  `particle_check`.

### Stacking
- From the top down: the prefix title, then the name with the guild sigil beside it, then the suffix title. Up and
  down offsets do not turn with the player, so a row under the name is safe.
- A missing row closes up, so a player with no guild and one title shows only two rows.
- Rows can't sit side by side, because an offset turns with the player, not with the camera.

### Guild sigil
- **How banners work today.** A guild banner is a background colour, a pattern in a colour and an emblem in a
  colour. There are 24 colours, 26 patterns and 53 emblems. The guild screen already draws a banner from white mask
  pictures tinted at runtime (`Common/UI/Custom/EterniaMod/Guild/Banner`).
- **The plan** is to do the same above heads:
  - Ship 79 white masks with the mod (1 field, 25 patterns, 53 emblems), shaped as a small shield.
  - Attach each guild's three layers as three particles, tinted through `ModelParticle`'s colour.
  - A new or changed guild then needs no new picture and causes no freeze.
- **Beside the name.** A particle has no sideways offset that follows the camera, so each mask is drawn at the left
  edge of a picture that is clear elsewhere and twice as wide as the gap it needs. The picture faces the camera, so the
  sigil always shows left of the name. Names differ in width, so the masks ship in a few gap widths (about 6), picked
  by the name's length. That is 79 x 6 small masks, kept low resolution because the sigil is only text height.
- **To prove first:**
  - the game nameplate's letter height and width per character, to size titles and pick the gap;
  - that a particle takes the attachment's tint (the spawner must set no colour);
  - that three particles in one spot draw in the right order.
- **Fallback if the layers fight:** draw each guild's sigil as one picture. New ones would be added in a batch at
  most every few minutes, accepting a short freeze then.

### Showing and hiding plates (copied from how ChatHeadsNametags does it, not yet proven in our client)
- **Per viewer**, the server remembers which plates it sent for each wearer.
- **When a wearer comes into view**, the plates are sent after the entity's spawn. An outbound watcher on
  `EntityUpdates` sees the spawn and any model update, and sends the plates right after.
- **To take a plate off or change it**, the server:
  1. sends that viewer the wearer's current model again (`EntityUpdates` with a `ModelUpdate`), which clears attached
     particles (`clearParticlesOnRemove`);
  2. then sends the current plates.
- **The owner is never sent their own plates.**
- **Removed entities** are forgotten for that viewer. Viewers are forgotten on disconnect and world change.
- **The height** comes from the wearer's model top, not a fixed number, so crouching, mounts and other models still
  work.
- All of this runs on the world thread from in-memory data:
  - titles come from `CollectionRuntime`;
  - banners come from the guild cache.

  There is no storage call on any of these paths.

### Removed
- `NameplateRuntime` anchors, the combat text resend loop, and the `Eternia_Nameplate_*` combat text styles (12
  files).
- The `nameplate-anchor` native smoke case, replaced by a new one.
- The founder anchor model, replaced by the founder design.
- `NameplateCombatStyles`, which only exists to keep our private styles off other entities.

Kept: hub NPC names in `ManagedHubServices`, which already use the game nameplate.

## Steps

1. **A concept sheet of the title designs and a few sample sigils**, drawn by the same code that will make the
   pictures. Gibson approves it before anything is built.
2. **Prove the rest in the real client** with NameplateBench, on a player, not a Kweebec:
   - a coloured nameplate on a real player, and whether the engine keeps the colour;
   - the heights of the stacked rows over a player;
   - taking a plate off and changing it with the model re-send;
   - a plate surviving a skin or equipment change;
   - a plate sent on coming into view;
   - looks at 15 and 32 blocks;
   - tinted sigil layers drawing in order.

   This needs a second player, a second account or a helper. Bots can't join a signed-in server.
3. **Build-time pictures:** the Gradle task, bundled fonts, the design per title, the sigil masks, spawners and
   systems. Check them with `particle_check`, `texture_check` and a sheet of every title.
4. **Name on the game nameplate**, with colour and re-applying.
5. **Plate sending:** per viewer state, stacked rows, the outbound watcher, removal by model re-send, owner hidden,
   and cleanup on disconnect and world change.
6. **Asset pop-up filter.**
7. **Remove the old system** and its assets. Add a native smoke case for the new one.
8. **Test:**
   - unit tests for the picture list, rows and per viewer state;
   - a bot run checking the packets (who gets which plates, and that the owner gets none);
   - a real client run with two players.

   Then add the changelog line, update the Notion task, and commit.

Shop titles with custom designs come later, on top of this.
