# The goblin campaign on a multiplayer server

Design for the Goblin breaches, the Forgotten Temple, the goblin lab (workbench and its repairs) and the Gobliterator in
The Deepworks. Written 2026-12-16 for Gibson to review. Nothing here is built yet.

## The goal in one line

**Progress is personal, play is shared.** Every player walks the whole vanilla goblin story themselves, and can bring
their party along for any part of it. Nobody loses a step because somebody else already took it.

## What happens today, and why it goes wrong

Vanilla Hytale was written for one world with one story. On our server that means:

| Piece | How vanilla does it | What players see on Eternia |
|---|---|---|
| Lab repairs (generator, tinkering bench, recipe sets, gate, teleporter, console) | Each repair raises a **server wide** game flag (`universe/resources/GameFlags.json`). Every temple copy restores its blocks from those flags when its chunks load. | The first player to repair the generator repairs it for everyone. Later players find a finished lab and never do the repairs. |
| Workbench recipes (breach keys, Deepworks key, goblin furniture) | A recipe needs augment tags, which come from the **repaired blocks around the bench** in that world (`CraftingRecipe.RequiredAugmentTags`, `AugmentBlocksUtils`). | Whoever stands in a repaired lab can craft everything it unlocks. |
| Forgotten Temple | The instance config has an `InstanceKey`, so `spawnInstance` always returns **one shared copy for the server** (`InstancesPlugin` line 390). Deleted 20 s after it empties. Even without the key, the portal block remembers the first copy it opened and sends everyone there (`TeleportInstanceInteraction`). | Strangers share one temple. Our `ForgottenTempleGate` also opens the gate for everyone once anyone has power. |
| Goblin breaches (the world event) | Started in **every world whose gameplay config lists them** (`Default.json`). The "prelude" breaches run until the server flag `goblin_lab_generator_found` is set, then stop for the whole server. Using the generator starts the "first" event, whose last stage starts the "perpetual" one. | Housing worlds get breaches, because `Eternia_Housing` inherits `Default`. New players never see the prelude after the first player finds the temple. |
| Breach portals and The Deepworks | A new copy per portal device, shared by anyone who walks into that device. | Strangers can walk into someone else's Deepworks run. |
| Gobliterator credit | Our stats give credit to anyone within 64 blocks. The one time admin prize is a server first. | Works, but credit follows distance, not who played. |

The root of it is one fact: **vanilla keeps all goblin progress in one store for the whole server.** The fix is to give
each player their own copy of that store and make every lab and portal read the right one.

We already solved the same problem once: Memories. Vanilla's recorded Memories are server wide too, and
`SharedMemoryUnlock` plus `PersonalMemories` made them personal by keeping vanilla's check satisfied and putting our own
per player check in front of it. The goblin campaign uses the same idea.

## The design

### 1. A personal goblin ledger for every player

- Each player has their own copy of the vanilla goblin flags: `goblin_lab_generator_found`, `goblin_lab_power`,
  `goblin_lab_bench`, `goblin_lab_recipe_a/b/c`, `goblin_lab_gate`, `goblin_lab_teleporter`, `goblin_breach_duration`.
  Same names, same levels, so vanilla's content keeps its meaning.
- Stored in our database like other player progress, loaded into memory when the player joins, written on the worker.
  Every check during play reads the in memory copy, never the database (AGENTS.md rules).
- The server wide vanilla flags stay at zero. The beta reset is the moment to clear them: the vanilla `Goblins_Reset`
  macro removes every goblin flag and resets the world events.
- `/e admin goblins <player> show|set|reset` for support and testing.

### 2. The Forgotten Temple: one copy per party

- Walking into the temple portal sends you to **your party's temple**. Not in a party: your own temple.
- We replace the portal's teleport with our own interaction. It calls vanilla's
  `spawnInstance(name, key, world, returnPoint)` with a key of our own, `temple-<host>`, so the same host always reaches
  the same open copy and nobody else's. This also bypasses the portal block's habit of remembering one copy.
- The copy belongs to whoever opens it, the **host**: the party leader if the leader is inside or arrives first,
  otherwise the first party member through the portal. The lab in that copy shows **the host's** progress.
- Party members who join later go into the same copy while it is open. Strangers never do.
- The copy is still deleted 20 s after the last person leaves, as vanilla does. Nothing lives in the world itself: it is
  rebuilt from the host's ledger every time.
- To keep the server healthy: a cap on open temple copies (start with 8). Past the cap, the portal says the temple is
  busy and to try again shortly.

**Credit for repairs.** When a repair is made in a copy, **every member of the host's party** gets it in their own
ledger **if it is their next step**, whoever paid the materials and wherever they are: in the temple, elsewhere in the
world, or offline. A party at the same point in the story moves forward together. A member who is behind gains
nothing they skipped, so no ledger ever holds a step without the ones before it, and their own temple still waits with
the steps they have not done. A player who already had the step loses nothing.

- Party membership is read at the moment of the repair. Offline members' ledgers are written on the worker like
  anyone else's.
- Joining a party only to be carried gains one step per repair at most, and only the step you were already on. That is
  the same as being invited to help, so no extra guard.

### 3. The goblin lab and its workbench

- Every repairable lab block (generator, tinkering bench, recipe sets A, B and C, fragment gate, teleporter, breach
  console) restores itself from **the host's ledger**, not the server flags. Our temple gate code changes the same way.
- Repairing one writes ledgers as above, not the server flag.
- The generator's first repair sends its message and title **only to the players in that copy**, not the whole server.
- **Crafting at the lab workbench follows the lab you stand in.** The game decides what the bench can make from the
  repaired blocks around it, so a guest in a host's finished lab can craft what that lab unlocks. That is vanilla's
  own rule, it needs no new hook, and the guest still had to be invited by the host.
- The breach console's longer portal time follows the ledger of the player who opens the breach portal.

### 4. Goblin breaches in the open world

- **Only adventure worlds have breaches.** Hub, housing worlds, guild estates and every instance get none. This is the
  bug to fix first, on its own:
  - give `Eternia_Housing` (and its build variant) an empty world events block, as vanilla's own instance configs do;
  - widen `DisabledWorldEvents` so it removes any world event entity in a world whose role is hub or housing, not only
    when the Hub switch is off. Two locks, because the vanilla code that starts global events does not check the per
    world switch;
  - an admin cleanup that removes breach prefabs and goblins already left in housing worlds, unless the beta wipe
    resets those worlds anyway.
- **What runs in adventure worlds.** With the server flag held at zero, vanilla's prelude never stops, and the "first"
  and "perpetual" events are never started because nobody uses the vanilla generator. So:
  - **The prelude keeps running for everyone.** It places small breaches 30 to 60 blocks from players. That is how a
    new player is led to the temple, and now every new player gets that lead, not just the first one. Veterans meet
    them too, as small goblin skirmishes.
  - **We start the ongoing breaches ourselves**, once, in each adventure world when it is set up, so the bigger
    breaches that keep goblins arriving are shared world content, like mobs.
  - Later refinement, if veterans find the prelude noisy: our own small director that places prelude breaches only
    near players whose own `goblin_lab_generator_found` is zero.
- **Claims.** Vanilla places breaches near any player with no idea of claims. In adventure worlds, a breach that lands
  on someone's claim is removed before it builds (the same system as above, checking the claim map).

### 5. Breach portals and The Deepworks (the Gobliterator)

- Keys are crafted at a lab (section 3), so each party earns its way in.
- A portal opened with a key belongs to its opener. **Only the opener's party can walk in.** Others are told it belongs
  to another group.
- Difficulty is set by the button in the arena, per copy, as vanilla does. Nothing to change.
- **Boss credit goes to everyone inside the copy** when the Gobliterator dies, instead of anyone within 64 blocks.
  Copies only hold one party, so that is the party that fought.
- A first kill record per player and difficulty in our stats (we already record kills), so titles and collections that
  follow the Gobliterator are personal. The admin "server first" prize stays as it is.

### 6. Parties and guilds

- **The party is the unit of play.** Temple copies, Deepworks copies, breach portals and boss credit all follow the
  party, because a party is small (8 at most), short lived and chosen for this.
- **Guilds do not hold goblin progress.** A guild lab with shared progress would be exactly the "someone else already
  did it" problem we are removing.
- What guilds can do (later, optional):
  - a guild role permission "Join members' dungeons", so guild members can enter a member's temple or Deepworks copy
    without forming a party first;
  - guild notices and a guild record of Gobliterator clears, for bragging rights.

### 7. Rules for the code

- Everything a portal or block checks during play reads in memory snapshots: the ledger (loaded on join), party
  membership (`PartyService.findAllNow`), guild membership (`membershipNow`). No database call on a world thread.
- Ledger writes and credit go to the worker, are idempotent (raise only, like vanilla), and survive shutdown.
- If the ledger is not loaded yet (a slow join), the portal asks the player to wait a moment rather than guessing.
- If the host leaves or the party breaks up mid run, the copy stays the host's until it empties. Nobody is kicked.

## What still needs proving before building

Each is a short spike on a test server.

1. **Every reader of the server flags.** Swap each for the copy's host ledger: `AugmentProgression` raise and restore,
   the `GameFlagCondition` and `SetGameFlag` interactions in the lab assets, `GameFlagLevelCondition` in world events,
   `PortalUpgradesConfig.UpgradeFlagKey` (breach duration) and `Forgotten_Temple_Persistance_Resync`. The likely route
   is asset overrides of the `GoblinLab_*` blocks with our own conditions, as `Bench_Memories` does.
2. **Our temple portal interaction.** Confirm `spawnInstance` with our own key gives a separate copy per host, and that
   the return point and loading screen behave as with the vanilla portal.
3. **Portal ownership.** Find the entry point to refuse strangers at breach portals and The Deepworks: the
   `PortalDevice` interaction or `EnterInstanceTeleporterEvent`.
4. **Gameplay config inheritance.** Confirm that a child config's empty world events block replaces the parent's.
5. **Starting the ongoing breaches by hand** in one adventure world, without the generator.
6. **Removing breaches on claims** before their prefab is pasted.
7. **The Deepworks chapter reward.** Confirm whether it shows again on every run or only once per player.

## Build order

1. **Stop breaches in housing and the Hub.** Small, safe, fixes a live bug. Ships on its own.
2. Personal ledger, admin command, beta reset of the server flags.
3. Lab blocks read the host's ledger; repair credit for the whole party.
4. Temple copy per party, with the cap.
5. Start the ongoing breaches in adventure worlds; remove breaches on claims.
6. Portal ownership for breach portals and The Deepworks; boss credit by copy.
7. Optional guild permission to join members' dungeons; optional prelude director.

Each step is tested with two and three test players on a real server: two parties in separate temples at once, a guest
joining a host who is ahead, a party breaking up mid run, a slow database, and a restart in the middle of a repair.

## Decisions (Gibson, 2026-12-16)

1. **Repair credit** goes to every member of the party for whom it is the next step, not only those in the temple.
2. **Crafting in a friend's lab:** the lab you stand in decides, as vanilla does.
3. **Guilds** hold no goblin progress. The "join members' dungeons" permission stays a later option.
4. **Temple cap:** 8 open temples at once for launch.
5. **Prelude breaches:** everyone keeps meeting them to start. The personal prelude director stays a later option.

6. **Per adventure world (2026-12-27):** goblin steps, like memories and teleporter limits, are kept per player in each
   adventure world. A temple copy belongs to a host and the world it was entered from
   (`eternia-temple-<host>-<world>`). Steps saved before this move once to the first adventure world the player is in.
   Admin commands use the player's current adventure world, or `--world=<name>`.

## Build status (2026-12-17)

Steps 1 to 6 of the build order are built. Step 7 (guild permission, prelude director) stays a later option.

- **Ledger:** `goblins/GoblinProgress`, `domain/GoblinLedgerService` (namespace `goblin_ledger`), in memory through
  `GoblinLedgers`; credits commit in order on a storage worker that drains at shutdown. Admin:
  `/e admin goblins show|set|reset <player>` and `/e admin goblins clearserver` for the old shared steps.
- **Lab:** the page ids `AugmentUpgrade` and `GoblinLabConsole` are registered again with `TempleUpgradePage` and
  `TempleConsolePage`; the bench tier listener and vanilla's restore system are replaced (`TempleRestoreSystem`).
  The generator, the temple resync and `Template_Goblin_Scientist` are asset overrides using
  `EterniaGoblinFlagCondition`, `EterniaSetGoblinFlag` and the `EterniaGameFlag` sensor. The generator no longer starts
  the server wide "first breach" event. Checks wait while a host's progress is still loading.
- **Temples:** `Forgotten_Temple_Portal_Enter` runs `EterniaTempleEntry`. Copies are named `eternia-temple-<host>`,
  keyed by that name, at most 8 open or opening; party members share the leader's (or any member's) open copy.
- **Breaches:** the perpetual event starts with the first adventure world. Vanilla's `WildernessLocation` site search
  is registered again as `ClaimFreeLocation`, which drops any site within 24 blocks of land in `WildLandIndex`.
- **Key portals:** vanilla's `Portal` interaction id is registered again with `OwnedPortalEntry`: the first player
  through owns it (normally the key user, who stands at the device; a stranger who steps in first takes it), only
  their party follows, and their own console level adds the breach time.
- **Boss credit:** everyone in an instance with a return point gets the kill; elsewhere the 64 block range stays.

Verified: unit tests; native case `goblin-temples` (two copies with their own keys, party credit, no shared flags,
reopened copy restores its host's generator, empty copies close and free their place, every portal asset owned, the
repair page and site search replaced); `temple-gate`; default native smoke (the ongoing breaches start with the trials
world); three headless players on a local server (a party sharing one temple, a player alone in another, the admin
command). Not yet exercised: a repair, console upgrade or bench tier made by a player through the screens (every credit
in the checks was made directly), a breach portal opened with a key, a breach site refused next to land, two party
members entering in the same second, the ninth party at the cap, the scientist's lines, a Gobliterator kill, and the
delayed storage and restart checks for the progress worker.

