# Picture nameplates: plan (2026-12-16)

Replace the damage number nameplates with the game's own nameplate for the name, and a picture above it for the
title. Evidence for every number here is in `HytaleMCP/projects/NameplateBench/RESULTS.md`.

## What Gibson decided

- The name uses the game's own nameplate, in a colour. The damage number lines go away completely.
- The title is a picture above the name. It has a clear background and gold letters with a dark outline, plus a
  diamond flourish on each side. The size is about 1.4 blocks wide. Gibson picked "A" in game.
- Nobody sees their own title.
- Asset pop-ups are never shown to players.

## What the tests proved

- A picture plate attached with `SpawnModelParticles` draws in the real client. Its spawner needs no
  `TotalParticles`, a long `ParticleLifeSpan` and `MaxConcurrentParticles` 1. With `TotalParticles` 1 it drew once
  and vanished.
- `Nameplate.setColor(Color)` takes any RGB colour, one colour for the whole name.
- **Adding a picture while the server runs** freezes every online player's game for 60 to 200 ms each time. Their
  client log shows it under `RebuildEntityRenderers` and `SetupFXAtlas`. Batching helps: 20 pictures at once cost
  about the same as 3 single adds.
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
- A Gradle task draws them into the mod's own pack with fonts bundled in the repo. The game host then never needs
  Java2D or system fonts. ChatHeadsNametags has a "no fonts on this server" fallback for exactly that failure.
- Each picture is cropped to its text and coloured from `TitleColors` (a gradient from that colour).
- Each picture gets one spawner and one system, written with the settings proven above.
- The Founder title keeps its crown, drawn into the Founder picture or kept as its own particle above it.

### Prefix and suffix together (decision needed, see below)
- Today one line reads "Prefix · Suffix".
- One picture per pair would be 15 × 39 + 54 = 639 pictures, about 7 MB on a player's first join. The client also
  packs every particle picture into one texture atlas, and no test has loaded more than 30.
- Two pictures stacked on two lines needs only 54.
- A side by side pair is not possible, because the offset turns with the player, not with the camera.

### Showing and hiding plates (copied from how ChatHeadsNametags does it, not yet proven in our client)
- **Per viewer**, the server remembers which plate it sent for each wearer.
- **When a wearer comes into view**, the plate is sent after the entity's spawn. An outbound watcher on `EntityUpdates`
  sees the spawn and any model update, and sends the plate right after.
- **To take a plate off or change it**, the server sends that viewer the wearer's current model again
  (`EntityUpdates` with a `ModelUpdate`). That clears attached particles (`clearParticlesOnRemove`). It then sends the
  new plate, if any.
- **The owner is never sent their own plate.**
- **Removed entities** are forgotten for that viewer. Viewers are forgotten on disconnect and world change.
- **The height** comes from the wearer's model top, not a fixed number, so crouching, mounts and other models still
  work.
- All of this runs on the world thread from in-memory data. There is no storage call on any of these paths.

### Guild line (decision needed, see below)
- Guild names are made by players at runtime, so they cannot be drawn at build time.

### Removed
- `NameplateRuntime` anchors, the combat text resend loop, and the `Eternia_Nameplate_*` combat text styles (12
  files).
- The `nameplate-anchor` native smoke case, replaced by a new one.
- The founder anchor model, if the crown moves into the picture.
- `NameplateCombatStyles`, which only exists to keep our private styles off other entities.

Kept: hub NPC names in `ManagedHubServices`, which already use the game nameplate.

## Steps

1. **Prove the rest in the real client** with NameplateBench, on a player, not a Kweebec:
   - a coloured nameplate on a real player, and whether the engine keeps the colour;
   - the title height over a player;
   - taking a plate off and changing it with the model re-send;
   - a plate surviving a skin or equipment change;
   - a plate sent on coming into view;
   - looks at 15 and 32 blocks;
   - a join with 639 pictures, if Gibson picks combined pairs.
   This needs a second player, a second account or a helper. Bots can't join a signed-in server.
2. **Build-time title pictures.** A Gradle task, bundled fonts, cropping, spawners and systems. Check them with
   `particle_check`, `texture_check` and a sheet of every title for Gibson to look at.
3. **Name on the game nameplate**, with colour and re-applying.
4. **Plate sending:** per viewer state, the outbound watcher, removal by model re-send, owner hidden, cleanup on
   disconnect and world change.
5. **Guild line**, as decided.
6. **Asset pop-up filter.**
7. **Remove the old system** and its assets. Add a native smoke case for the new one.
8. **Test:**
   - unit tests for the picture list and the per viewer state;
   - a bot run checking the packets (who gets which plate, and that the owner gets none);
   - a real client run with two players.
   Then add the changelog line, update the Notion task, and commit.

## Decisions for Gibson

1. **Guild line.** Default: a picture plate for each guild, drawn when the guild is made or renamed. New ones are
   added in a batch at most every few minutes, so a freeze happens rarely. Until then the guild shows nothing.
   The alternative is plain text, which needs no pictures but has to fit in the one nameplate line.
2. **Prefix and suffix.** Default: two stacked pictures (54 pictures). The alternative is one combined picture per
   pair (639 pictures, about 7 MB on a first join, and the atlas limit untested).
