// Supporter ranks as players see them on the store. Prices come from Tebex; this is what each rank gives.
// Keep in step with the game's Ranks/rewards.json and SupporterRanks (XP bonus). Ids starborn, celestial and cosmic
// show as Settler, Steward and Elder.
export const LADDER=['wanderer','starborn','celestial','cosmic'];
export const RANK_IDS=['founder',...LADDER,'eternal'];
export const FOUNDER_SLOTS=50;
export const RANKS={
 wanderer:{name:'Wanderer',color:'#a9c8a0',perks:['Wanderer name title and colour','2 more titles (in development)','Wanderers Cape','1 pet','2 decorations (in development)','A house (in development)','5% more season pass XP']},
 starborn:{name:'Settler',color:'#8fd3ff',perks:['Settler name title and colour','2 more titles (in development)','1 cosmetic (in development)','1 pet','2 decorations (in development)','A house (in development)','1 free plot voucher','10% more season pass XP']},
 celestial:{name:'Steward',color:'#b3a6ff',perks:['Steward name title and colour','2 more titles (in development)','2 cosmetics (in development)','1 pet','2 decorations (in development)','A house (in development)','1 free plot voucher','20% more season pass XP']},
 cosmic:{name:'Elder',color:'#ff8fd8',perks:['Elder name title and colour','2 more titles (in development)','2 cosmetics (in development)','1 pet','2 decorations (in development)','A house (in development)','1 free plot voucher','1 free guild plot voucher','30% more season pass XP']},
 founder:{name:'Founder',color:'#ffd447',perks:['Gold Founder title with a crown beside your name in chat when equipped','Founding and Member titles','Founders Cape and Founders Crown','Founders Badge (in development)','Fafnir, a dragon to ride','Corn King pet','The Founder\'s House, with Fafnir perched on its roof','A decoration (in development)','1 free plot voucher','2 free house hexagon vouchers','2 free production hexagon vouchers','20% more season pass XP, on top of your other ranks']},
 eternal:{name:'Eternal',color:'#5ef2e6',perks:['Eternal name title, colour and pet while subscribed','2 more titles while subscribed (in development)','3 cosmetics, 2 decorations and a house to keep (in development)','2 free plot vouchers to keep','1 free guild plot voucher right away, yours to keep after 3 months','50% more season pass XP while subscribed, on top of your other ranks']}
};
// Pictures for "See what you get": every reward already chosen in the game's Ranks/rewards.json, in the same order.
// test/rank-contents.test.js fails when the two differ.
const PLOT=['eternia:voucher/plot','Plot voucher','Makes your next plot free'],GUILD=['eternia:voucher/guild_plot','Guild plot voucher','Makes a new guild plot free'];
export const REWARDS={
 founder:[['eternia:wearable/founders_cape','Founders Cape','Something to wear'],['eternia:wearable/founders_crown','Founders Crown','Something to wear'],
  ['eternia:title/founding','Founding','Title before your name'],['eternia:title/member','Member','Title after your name'],
  ['eternia:pet/corn_buddy_crowned','Corn King','Pet'],['eternia:mount/fafnir','Fafnir','Mount to ride'],['eternia:house/founders_house',"Founder's House",'House for your plot'],PLOT,
  ['eternia:voucher/house_hex','House hexagon voucher','Makes a house hexagon free',2],['eternia:voucher/production_hex','Production hexagon voucher','Makes a production hexagon free',2]],
 wanderer:[['eternia:wearable/wanderers_cape','Wanderers Cape','Something to wear'],['eternia:pet/moss_hedgehog','Moss Hedgehog','Pet']],
 starborn:[['eternia:pet/starling_owlet','Starling Owlet','Pet'],PLOT],
 celestial:[['eternia:pet/moonmoth_fox','Moonmoth Fox','Pet'],PLOT],
 cosmic:[['eternia:pet/nebula_axolotl','Nebula Axolotl','Pet'],PLOT,GUILD],
 eternal:[['eternia:pet/aether_drakeling','Aether Drakeling','Pet while you are subscribed'],[...PLOT,2],[...GUILD.slice(0,2),'Yours to keep after 3 months']]
};
/** Everything a rank gives, the rank itself first and then the ranks below it: [{id,name,detail,quantity,from}]. */
export function rankContents(rank){
 const step=LADDER.indexOf(rank),ranks=step<0?[rank]:LADDER.slice(0,step+1).reverse();
 return ranks.flatMap(from=>[['eternia:title/rank_'+from,RANKS[from].name,from==='eternal'?'Title while you are subscribed':'Title before your name'],...REWARDS[from]]
  .map(([id,name,detail,quantity=1])=>({id,name,detail,quantity,from:from===rank?null:from})));
}
