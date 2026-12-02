# Discounted Crown Store sets

The Eclipse Court set is the reference listing in `Server/EterniaMod/CrownShop/eclipse_court_set.json`. Add one standalone listing for each piece, then a separate set listing with the same collection unlock IDs in its benefits. Include all listings in `catalog.index`. A set icon belongs under `Common/UI/Custom/EterniaMod/Catalog/store/<listing name>/icon.png`.

Set `bundlePrices` to a map from each benefit's content ID to its discounted price in whole Crowns. Every share must be positive. The shares must sum to the set's listed price. Each benefit must unlock exactly one distinct permanent item. Keep existing revision numbers immutable and publish a new revision when changing prices or contents.

The checkout price is the sum of the discounted shares for pieces the player does not own. Ownership from rewards or staff grants counts too. The store compares that price with buying the missing pieces through currently listed individual offers. If any piece lacks a purchasable standalone offer, the store omits the savings claim.

Checkout rechecks the price and the missing pieces before charging. Receipts record the actual debit, and only newly delivered unlocks receive grants.
