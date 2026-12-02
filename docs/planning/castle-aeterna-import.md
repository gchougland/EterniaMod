# Castle Aeterna import

Castle Aeterna is the backdrop beyond the Hub gate. The first import needs an exterior that reads from the town square, the gate and the bridge approach. Interiors can wait. Prowl's original Bedrock build is the reference for the silhouette and entrances.

## Establish the site

1. Obtain a copy of the original Bedrock world or structure export from the builders. Record its version, dimension, bounding coordinates, and which entrance should face the Hub. Work from a copy.
2. Measure the outermost walls, towers, foundations and gate projections in the export. The planning discussion gives approximately 272 by 272 for the castle and mentions 400 by 400 for the site. Record the measured structure and the additional space needed for water, banks, approaches and bridges separately.
3. Survey a copy of the selected Hub world. Record its seed, the Hub gate coordinates and facing, water elevation, existing roads, public plots and arrival point. The December 1 alpha boot logged seed `1791306372602` for `Hub`. A saved archive named `hub world.zip` uses the `eternia1` housing seed instead. Confirm the intended beta save before using either.
4. Overlay the measured footprint and draw each potential bridge against the existing Hub paths. Compare the existing shoreline and a carved river island from player eye height at the gate. Record Prowl's site choice, bridge count, closed entrances and anchor coordinates before terraforming.

## Convert one gate first

Export a gate, a roof slope and an adjacent tower as a pilot. Make a mapping from the Bedrock block and state to a Hytale asset and rotation. Start with the local town wall palette of stone brick, smooth stone brick, decorative brick and cobble footings. Review roof colour beside the actual tavern. List substitutions for stairs, slabs, walls, doors, glass and lighting. Keep a list of unresolved states with their counts.

Place the pilot in an isolated copy with an uneven bank. Check the approach width, door clearance, stair direction, crenellations and tower profile against the source. Have the builders review both a daylight view from the Hub and a close view of the gate before converting the rest.

## Assemble and verify

Split the exterior into wall runs, gates, towers and the keep. Give every piece an origin in one shared coordinate frame. Record the rotation, dimensions and touching edges. Mark exactly which interior cells clear terrain and leave the space outside the structure transparent. Check adjoining wall walks and foundations after rotation.

Rehearse placement in the copied world. Capture before and after views at the square, gate, bridge and shoreline. Walk the open route and confirm closed entrances cannot strand a player. Check that the Hub arrival, NPCs, world portal, roads and existing plots still work. Measure placement time and inspect the log during the rehearsal. If the result fails, restore the copied world and adjust the pieces.

The live placement is a separate operation. It needs the approved site drawing, reviewed prefab set, a restorable world backup and an operator window. The town builder's undo covers edits it owns. A separately imported castle needs its own restoration rehearsal.

## References

- [Hub World design and site discussion](https://app.notion.com/p/412eea55c787816586acf4b8b55e510a)
- [Hub town placement and backup scope](../implementation/town-placement.md)
