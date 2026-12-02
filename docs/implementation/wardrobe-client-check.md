# Custom wardrobe verification

Equipping a shirt, trousers, or hat should hide the character creator layers it covers. Unequipping should restore those layers. Armor visibility is independent of this selection.

The December 2 alpha client showed only underwear when the server added custom meshes to a model still identified as the default player and also sent a skin with the covered clothing removed. An attachment count on the server and an offline picture both passed on that broken build.

The revised model uses a distinct appearance ID for the wearer, resolves the uncovered skin layers and their colors from the installed cosmetic registry, and includes the selected wardrobe meshes. Keep the underlying player skin intact while this model is active. The [Wardrobe implementation](https://github.com/jacksonhardaway/wardrobe/blob/main/src/main/java/dev/hardaway/wardrobe/impl/player/PlayerWardrobeSystems.java) demonstrates the distinct model ID and complete appearance approach.

The isolated `wardrobe` smoke case checks the model identity, body texture, skin tone, native face details, all three wardrobe meshes, unchanged underlying skin and restoration of the original model. It writes the synthetic appearance to `wardrobe-avatar-preview.json` in its own working directory for offline inspection.

For acceptance on a graphical client, equip the diadem, doublet and trousers together with helmet and pants visibility turned off. Check third person and the inventory preview, then have a second player look. Swap the diadem for the hat and unequip the trousers. Verify the other pieces stay on and the original pants return. The native smoke test does not replace these checks.
