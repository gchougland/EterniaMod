import {api,el,link,notice} from './api.js';
import {saleBadge,closedReason} from './season-sale.js';
import {FOUNDER_SLOTS,LADDER,RANK_IDS,RANKS,rankContents} from './ranks.js';
import {picture} from './seasons.js';
const money=(amount,currency)=>new Intl.NumberFormat(undefined,{style:'currency',currency}).format(amount);
export function purchaseNotice(){
 const note=el('p',undefined,'sales-final'),icon=el('img'),copy=el('span'),terms=link('Read the Tebex terms','https://checkout.tebex.io/terms','');
 icon.src='/icons/crown.svg';icon.alt='';icon.width=20;icon.height=20;terms.target='_blank';terms.rel='noopener noreferrer';
 copy.append(el('strong','All sales are final.'),document.createTextNode(' Crowns are digital goods, so we cannot offer refunds except where the law requires it. '),terms);
 note.append(icon,copy);return note;
}
// Pictures of everything a rank gives, in a dialog over the store.
function showContents(rank){
 const info=RANKS[rank],box=el('dialog',undefined,'rank-contents'),title=el('h2',info.name,'rank-name'),grid=el('div',undefined,'collection-grid');
 box.style.setProperty('--rank',info.color);title.id='rank-contents-title';box.setAttribute('aria-labelledby',title.id);
 for(const item of rankContents(rank)){
  const card=el('div',undefined,'collection-card'),art=el('div',undefined,'collection-art'),name=item.name+(item.quantity>1?' × '+item.quantity:'');
  const isTitle=item.id.startsWith('eternia:title/');
  if(isTitle){const word=el('span',item.name,'rank-title-art');if(item.id.startsWith('eternia:title/rank_'))word.style.color=RANKS[item.from||rank].color;art.append(word);}
  else art.append(picture(item.id,''));
  card.append(art,el('h3',name),el('p',item.detail+(item.from?' (from '+RANKS[item.from].name+')':''),'muted'));grid.append(card);
 }
 const head=el('header'),close=el('button','Close');close.type='button';close.onclick=()=>box.close();head.append(title,close);
 const pending=info.perks.some(p=>p.includes('(in development)'));
 box.append(head,el('p','See pets, mounts, clothes and houses in 3D in the game: open your Journal, then Collection, then Ranks.','muted'),grid);
 if(pending)box.append(el('p','Rewards marked in development are not pictured. You get them when you next log in after they are ready.','muted'));
 box.onclick=e=>{if(e.target===box)box.close();};box.onclose=()=>box.remove();
 document.body.append(box);box.showModal();
}
let sdk;
function loadCheckout(){
 if(window.Tebex?.checkout)return Promise.resolve(window.Tebex);
 if(sdk)return sdk;
 sdk=new Promise((resolve,reject)=>{const script=document.createElement('script');script.src='https://js.tebex.io/v/1.js';script.async=true;
  const timer=setTimeout(()=>{script.remove();sdk=null;reject(new Error('Checkout did not load. Please try again.'));},15000);
  script.onload=()=>{clearTimeout(timer);if(window.Tebex?.checkout)resolve(window.Tebex);else{sdk=null;reject(new Error('Checkout is unavailable.'));}};
  script.onerror=()=>{clearTimeout(timer);script.remove();sdk=null;reject(new Error('Checkout could not load. Please check your connection.'));};document.head.append(script);});return sdk;
}
export async function treasury(view,state){
 const intro=el('section',undefined,'treasury-intro');intro.append(el('div','The Crown treasury','eyebrow'),el('h1','A little more magic.'),el('p','Choose your Crowns, then find something you love in the Crown Store. Furnish your home, meet a companion, or create a new look.','muted'),purchaseNotice());view.append(intro);
 const balance=el('div',undefined,'treasury-account');view.append(balance);
 function showBalance(crowns){
  if(!state.user)return;
  if(!crowns){balance.replaceChildren(el('span','Your balance is temporarily unavailable.','muted'));return;}
  balance.replaceChildren(el('span',state.user.name,'pill'),el('strong',new Intl.NumberFormat().format(crowns.available)+' Crowns'),el('span',crowns.owed?'Crowns owed after a refund: '+crowns.owed:'Your current in game balance','muted'));
 }
 async function refreshBalance(){try{showBalance((await api('/api/account')).crowns);}catch{showBalance(null);}}
 const panel=el('section',undefined,'panel checkout-review');panel.hidden=true;panel.setAttribute('aria-live','polite');view.append(panel);
 const grid=el('div',undefined,'crown-grid');view.append(grid);let loading=false,eventsBound=false;
 async function showCheckout(result){
  panel.hidden=false;panel.replaceChildren();
  if(result.status==='authorize'){panel.append(el('h2','Confirm your Hytale profile'),el('p','Tebex needs to confirm your profile before payment. Choose the same profile you used to sign in here.'),link('Continue with Hytale',result.authUrl,'button primary'));return;}
  const pack=data?.offers?.find(p=>p.id===result.packageId),rank=rankData?.ranks?.find(r=>r.packageId===result.packageId);
  const what=pack?new Intl.NumberFormat().format(pack.crowns)+' Crowns for ':rank?(rank.upgradeFrom?'Upgrade from '+RANKS[rank.upgradeFrom].name+' for ':rank.subscription?'Monthly subscription for ':'Rank for '):'Checkout for ';
  panel.append(el('div','Review your purchase','eyebrow'),el('h2',pack?.name||(rank?rank.name+' rank':'Your purchase')),el('p',what+state.user.name),el('div',money(result.price,result.currency),'number'),el('p','Tebex handles payment. Any final taxes and payment details are shown at checkout.','muted'));
  panel.append(purchaseNotice());
  panel.append(creatorBox(result));
  const pay=el('button','Loading secure checkout…','primary');pay.disabled=true;panel.append(pay);
  const fallback=link('Open secure checkout in a new tab',result.checkoutUrl);fallback.target='_blank';fallback.rel='noopener noreferrer';panel.append(fallback);
  const again=el('button','Choose another package');again.onclick=()=>{panel.hidden=true;grid.scrollIntoView({block:'nearest',behavior:'auto'});};panel.append(again);
  try{const Tebex=await loadCheckout();Tebex.checkout.init({ident:result.ident,theme:'dark',colors:[{name:'primary',color:'#d8b66b'},{name:'secondary',color:'#6c9a87'}]});
   if(!eventsBound){
    Tebex.checkout.on('payment:complete',()=>{panel.hidden=true;notice('Checkout finished. Your purchase arrives in game once delivery is confirmed.');loadRanks();});
    Tebex.checkout.on('payment:error',()=>notice('Payment could not be completed. You can try again in checkout.',true));eventsBound=true;
   }
   pay.textContent='Continue to secure payment';pay.disabled=false;pay.onclick=()=>{try{Tebex.checkout.launch();}catch{notice('Use the secure checkout link to continue.',true);}};
  }catch(e){pay.textContent='Checkout could not load';notice(e.message+' You can use the secure checkout link instead.',true);}
  panel.scrollIntoView({block:'nearest',behavior:'auto'});
 }
 // Optional: a creator's code gives that creator a share of this purchase. It does not change the price.
 function creatorBox(result){
  const box=el('form',undefined,'creator-code');
  const send=async(code,button,label)=>{if(loading)return;loading=true;button.disabled=true;button.textContent='Saving…';
   try{await showCheckout(await api('/api/store/checkout/creator-code',{method:'POST',body:JSON.stringify({code})}));notice(code===null?'Creator code removed.':'Creator code added. Thank you for supporting them!');}
   catch(e){notice(e.message,true);button.disabled=false;button.textContent=label;}finally{loading=false;}};
  if(result.creatorCode){
   const remove=el('button','Remove');remove.type='button';remove.onclick=()=>send(null,remove,'Remove');
   box.append(el('label','Supporting creator','eyebrow'),el('div',undefined,'creator-code-row'));
   box.lastChild.append(el('strong',result.creatorCode,'pill'),remove);return box;
  }
  const input=el('input');input.name='creatorCode';input.maxLength=64;input.autocomplete='off';input.spellcheck=false;input.placeholder='Creator code';input.id='creator-code';
  const apply=el('button','Apply');apply.type='submit';
  const label=el('label','Creator code (optional)','eyebrow');label.htmlFor='creator-code';
  box.append(label,el('p','Got a code from a creator? Enter it to give them a share of this purchase. Your price stays the same.','muted'),el('div',undefined,'creator-code-row'));
  box.lastChild.append(input,apply);
  box.onsubmit=e=>{e.preventDefault();const code=input.value.trim();if(code)send(code,apply,'Apply');else input.focus();};
  return box;
 }
 let data,rankData;
 // Supporter ranks: one card each, priced for the signed in player (an upgrade costs the difference).
 const rankSection=el('section',undefined,'rank-section');
 rankSection.append(el('div','Supporter ranks','eyebrow'),el('h2','Support Eternia, shine in style'),el('p','Ranks are one time purchases, except Eternal, which is monthly. Already have a rank? Upgrading only costs the difference.','muted'));
 rankSection.append(el('p','Some rewards are still in development. If you have the rank, you get them when you next log in after they are ready.','muted'));
 const rankGrid=el('div',undefined,'rank-grid');rankSection.append(rankGrid);
 rankGrid.before(el('p','Your highest rank from Wanderer through Elder sets your base season pass XP bonus. Founder adds 20% and an active Eternal subscription adds another 50%. With Elder and both bonuses, you earn 100% more season pass XP.','rank-xp-note'));
 const money2=(amount,currency)=>money(amount,currency);
 async function loadRanks(){
  try{
   rankData=await api('/api/store/ranks');
   showBalance(rankData.crowns);
   renderRanks(rankData.ranks);
  }catch(e){
   showBalance(null);
   renderRanks(RANK_IDS.map(rank=>({rank})),e.message);
  }
 }
 function renderRanks(ranks,pendingMessage){
  rankGrid.replaceChildren();
  for(const rank of ranks){
   const info=RANKS[rank.rank],card=el('article',undefined,'card rank-card');card.style.setProperty('--rank',info.color);
   card.append(el('h3',info.name,'rank-name'));
   if(rank.rank==='founder'){
    card.classList.add('rank-founder');
    card.append(el('p',`Limited to ${FOUNDER_SLOTS} slots`,'founder-limit'));
    card.append(el('p','Already a Founder? New Founder rewards arrive the next time you sign in to the game after they are released.','muted'));
   }
   if(rank.rank==='eternal')card.classList.add('rank-eternal');
   const step=LADDER.indexOf(rank.rank);
   if(step===0)card.append(el('p','Wanderer rewards','rank-includes'));
   if(step>0)card.append(el('p',`All ${RANKS[LADDER[step-1]].name} rewards, plus`,'rank-includes'));
   const perks=el('ul',undefined,'rank-perks');for(const perk of info.perks)perks.append(el('li',perk));card.append(perks);
   const look=el('button','See what you get','rank-look');look.type='button';look.onclick=()=>showContents(rank.rank);card.append(look);
   if(pendingMessage){card.append(el('p',rank.rank==='founder'?pendingMessage:'Coming soon','muted rank-price'));rankGrid.append(card);continue;}
   if(rank.owned){card.append(el('strong',rank.subscription?'Subscribed':'You have this rank','rank-owned'));rankGrid.append(card);continue;}
   if(rank.packageId===undefined){card.append(el('p','Coming soon','muted rank-price'));rankGrid.append(card);continue;}
   card.append(el('strong',money2(rank.price,rank.currency)+(rank.subscription?' a month':''),'rank-price'));
   if(rank.upgradeFrom)card.append(el('p','Upgrade price from '+RANKS[rank.upgradeFrom].name,'muted rank-upgrade'));
   if((rank.publicPurchase||rankData.checkoutEnabled)&&!state.user&&state.authConfigured)card.append(link('Sign in to purchase','/auth/login?returnTo=store','button primary'));
   else if(!(rank.publicPurchase||rankData.checkoutEnabled)){const wait=el('button','Not available yet','primary');wait.disabled=true;card.append(wait);}
   else{const label=rank.upgradeFrom?'Upgrade':rank.subscription?'Subscribe':'Choose rank',buy=el('button',label,'primary');buy.disabled=!state.user;
    buy.onclick=async()=>{if(loading)return;loading=true;buy.disabled=true;buy.textContent='Preparing checkout…';try{await showCheckout(await api('/api/store/checkout',{method:'POST',body:JSON.stringify({packageId:rank.packageId})}));}catch(e){notice(e.message,true);}finally{loading=false;buy.disabled=false;buy.textContent=label;}};card.append(buy);}
   rankGrid.append(card);
  }
 }
 view.append(rankSection);
 renderRanks(RANK_IDS.map(rank=>({rank})),'Checking availability…');
 const rankRequest=loadRanks();
 try{data=await api('/api/store');}catch(e){grid.append(el('div',e.message,'empty'));return;}
 if(!data.checkoutEnabled)view.insertBefore(el('p','Crown purchases are coming soon.','notice'),grid);
 for(const [index,pack] of data.offers.entries()){
  const card=el('article',undefined,'card crown-package tier-'+index),icon=el('img');icon.src='/icons/crown.svg';icon.alt='';icon.width=100;icon.height=100;
  // Seasonal packages sell only while their season runs; the server refuses them outside it too.
  const tag=saleBadge(pack.sale),closed=pack.sale&&!pack.sale.purchasable;
  if(tag){const badge=el('span',tag.text,'sale-badge '+tag.tone);badge.title=tag.title;card.append(badge);}
  card.append(icon,el('h2',pack.name),el('div',new Intl.NumberFormat().format(pack.crowns),'number'),el('div','Crowns','eyebrow'),el('p',pack.bonus?'Includes '+new Intl.NumberFormat().format(pack.bonus)+' bonus Crowns.':'Spend on your next favorite in Eternia.',pack.bonus?'crown-bonus':undefined));
  if(closed)card.append(el('p',closedReason(pack.sale.season,pack.sale),'sale-note'));
  card.append(el('strong',money(pack.price,pack.currency),'crown-price'));
  if(closed){const shut=el('button',pack.sale.state==='upcoming'?'Coming soon':pack.sale.state==='ended'?'No longer sold':'Not on sale','primary');shut.disabled=true;card.append(shut);}
  else if(data.checkoutEnabled&&!state.user&&state.authConfigured)card.append(link('Sign in to purchase','/auth/login?returnTo=store','button primary'));
  else{const buy=el('button','Choose package','primary');buy.disabled=!data.checkoutEnabled||!state.user;
   buy.onclick=async()=>{if(loading)return;loading=true;buy.disabled=true;buy.textContent='Preparing checkout…';try{await showCheckout(await api('/api/store/checkout',{method:'POST',body:JSON.stringify({packageId:pack.id})}));}catch(e){notice(e.message,true);}finally{loading=false;buy.disabled=false;buy.textContent='Choose package';}};card.append(buy);}
  grid.append(card);
 }
 if(!data.offers.length)grid.append(el('div','Crown packages will appear here once the treasury is connected.','empty'));
 view.append(el('p','Crowns do not expire and cannot be traded. They are separate from the Coins earned through play.','muted crown-fineprint'));
 view.append(el('p','Secure payments powered by Tebex.','muted'));
 if(state.user){
  const actions=el('div',undefined,'actions'),refresh=el('button','Refresh balance');
  refresh.onclick=refreshBalance;
  actions.append(refresh);
  if(state.user.admin)actions.append(link('Manage treasury','/admin/commerce'));
  view.append(actions);
 }
 await rankRequest;
 const query=new URLSearchParams(location.search);
 if(query.get('checkout')==='authorize'&&query.get('state')){const stateToken=query.get('state');history.replaceState(null,'','/store');try{await showCheckout(await api('/api/store/checkout/resume',{method:'POST',body:JSON.stringify({state:stateToken})}));}catch(e){notice(e.message,true);}}
 else if(query.get('checkout')==='returned')notice('Check your balance here after Tebex confirms payment and Eternia completes delivery.');
 else if(query.get('checkout')==='cancelled')notice('Checkout closed. You can choose a package whenever you are ready.');
}
