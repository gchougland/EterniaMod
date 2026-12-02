# Private creator filming sessions

Use this procedure on a dedicated, authenticated preview server once the team has approved its host, content and guest list. The native fly camera permission applies throughout the server. Give the preview its own database, permissions store and world files. If copying the Hub, include only material approved for filming. Exclude player saves, private plots, credentials and production commerce connections.

## Admit a creator

1. Keep the server private during setup. Run `whitelist enable` in its console.
2. Run `whitelist add <creator-username>` for each approved account. Grant camera access to that account with `perm user add <creator-uuid> hytale.camera.flycam`. No operator, building or Creative permission is needed.
3. Test two fresh connections before inviting anyone. The approved creator should enter. An ordinary account off the list should be disconnected before entering. During the local rehearsal the console reported that the whitelist was disabled immediately after enabling it, even though it rejected the ordinary account. Confirm privacy with the connection test.
4. In client settings, find **Toggle Fly Camera** and use its assigned key. **Toggle Fly Camera Control Target** switches whether movement controls the camera or the player.

## End access

Run `perm user remove <creator-uuid> hytale.camera.flycam`. With no other camera grant, a connected creator is taken out of fly camera immediately. Run `whitelist remove <creator-username>` to prevent future joins. If access must end immediately, also disconnect the player. Leave the whitelist enabled on a private preview server.

## Local verification

Two ordinary test accounts requested fly camera through the native client protocol. Before the grant the first account was refused. After the grant it received `SetFlyCameraMode(entering=true)`, while the other account received the permission denial. Revocation sent `entering=false` without a client request, and another request to enter was refused. With only the creator allowlisted, that account rejoined and the server rejected the other with `client.general.disconnect.notWhitelisted`.

The rehearsal used loopback and synthetic identities. It verified admission and camera permission handling. A hosted authentication test and a graphical recording session are still needed before opening a real preview.
