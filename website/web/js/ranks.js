// Supporter ranks as players see them on the store. Prices come from Tebex; this is what each rank gives.
// Keep in step with the game's Ranks/rewards.json and SupporterRanks (XP bonus). Ids starborn, celestial and cosmic
// show as Settler, Steward and Elder.
export const LADDER=['wanderer','starborn','celestial','cosmic'];
export const RANK_IDS=['founder',...LADDER,'eternal'];
export const FOUNDER_SLOTS=50;
export const RANKS={
 wanderer:{name:'Wanderer',color:'#a9c8a0',perks:['Wanderer name title and colour','2 more titles (in development)','1 cosmetic (in development)','1 pet','2 decorations (in development)','A house (in development)','5% more season pass XP']},
 starborn:{name:'Settler',color:'#8fd3ff',perks:['Settler name title and colour','2 more titles (in development)','1 cosmetic (in development)','1 pet','2 decorations (in development)','A house (in development)','1 free plot voucher','10% more season pass XP']},
 celestial:{name:'Steward',color:'#b3a6ff',perks:['Steward name title and colour','2 more titles (in development)','2 cosmetics (in development)','1 pet','2 decorations (in development)','A house (in development)','1 free plot voucher','20% more season pass XP']},
 cosmic:{name:'Elder',color:'#ff8fd8',perks:['Elder name title and colour','2 more titles (in development)','2 cosmetics (in development)','1 pet','2 decorations (in development)','A house (in development)','1 free plot voucher','1 free guild plot voucher','30% more season pass XP']},
 founder:{name:'Founder',color:'#ffd447',perks:['Gold Founder title with a crown beside your name in chat when equipped','Founding and Member titles','Founders Cape and Founders Crown','Founders Badge (in development)','Fafnir, a dragon to ride','Corn King pet','The Founder\'s House, with Fafnir perched on its roof','A decoration (in development)','1 free plot voucher','2 free house hexagon vouchers','2 free production hexagon vouchers','20% more season pass XP, on top of your other ranks']},
 eternal:{name:'Eternal',color:'#5ef2e6',perks:['Eternal name title, colour and pet while subscribed','2 more titles while subscribed (in development)','3 cosmetics, 2 decorations and a house to keep (in development)','2 free plot vouchers to keep','1 free guild plot voucher right away, yours to keep after 3 months','50% more season pass XP while subscribed, on top of your other ranks']}
};
