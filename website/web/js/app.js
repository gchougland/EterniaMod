import {mountPlayersOnline} from './players-online.js';
import {api,el,link,identityBar,notice} from './api.js';
import {treasury} from './treasury.js?v=2';
import {seasons} from './seasons.js';
import {collection} from './collection.js';
const view=document.querySelector('#view'),path=location.pathname;
document.querySelectorAll('nav a').forEach(a=>{if(a.pathname===path)a.setAttribute('aria-current','page');});
const publicPage=['/','/about','/rules'].includes(path);
const session=identityBar();
if(publicPage)session.catch(()=>{});
const state=publicPage?null:await session;
view.replaceChildren();
function heading(kicker,title,description){view.append(el('div',kicker,'eyebrow'),el('h1',title));if(description)view.append(el('p',description,'muted'));}
function card(title,text){const c=el('article',undefined,'card');c.append(el('h3',title),el('p',text));return c;}
if(path==='/'){
 if(['#discover','#chapters'].includes(location.hash)){
  location.replace('/about'+location.hash);
 }else{
  document.title='Player home | Eternia';
  view.innerHTML=`<h1>Player home</h1>
   <p class="realm-online"><span class="online-dot" aria-hidden="true"></span><span data-online-text></span></p>
   <div class="grid player-tools">
    <a class="card" href="/owned"><h2>Your collection</h2><p>Browse your houses, pets, outfits and titles.</p></a>
    <a class="card" href="/seasons"><h2>Season passes</h2><p>Check your progress and explore the rewards.</p></a>
   </div>
   <div class="actions"><a class="button" href="/account">Your account</a><a class="button" href="/store">Visit the store</a></div>`;
  mountPlayersOnline(view.querySelector('.realm-online'));
 }
}else if(path==='/about'){
 document.title='About Eternia';
 const {landing}=await import('./landing.js');
 landing(view);
 if(location.hash)document.getElementById(location.hash.slice(1))?.scrollIntoView();
}else if(path==='/rules'){
 document.title='Realm rules | Eternia';
 view.append(el('h1','Realm rules'));
 try{
  const response=await fetch('/api/v1/realm-rules');
  if(!response.ok)throw new Error();
  const rules=await response.json();
  if(rules.draft)view.append(el('p','Current draft','muted'));
  const list=el('ol',undefined,'realm-rules');
  for(const rule of rules.rules)list.append(el('li',rule));
  view.append(list);
 }catch{view.append(el('p','The rules could not be loaded. Please try again.'));}
}else if(path==='/store'){
 await treasury(view,state);
}else if(path==='/seasons'){
 await seasons(view,state);
}else if(path==='/owned'){
 await collection(view,state);
}else{
 const titles={account:['Your account','Welcome back.'],seasons:['Season passes','Your next chapter.']},kind=path.slice(1);heading(...(titles[kind]||titles.account));
 if(!state.user){view.append(el('div',state.authConfigured?'Sign in with Hytale to view your account.':'Account access will open after Hytale sign-in is configured.','empty'));}
 else try{const data=await api('/api/account');view.append(el('div',(data.source==='local-fixture'?'Local fixture · ':'')+'Updated '+new Date(data.updatedAt||Date.now()).toLocaleString(),'meta'));
 const grid=el('div',undefined,'grid');
 if(kind==='account'){const stats=data.stats||{},labels={playtimeHours:'Hours played',mobsDefeated:'Mobs defeated',resourcesGathered:'Resources gathered'};for(const[k,label]of Object.entries(labels)){const value=stats[k],formatted=value==null?'Not recorded':new Intl.NumberFormat(undefined,{maximumFractionDigits:k==='playtimeHours'?1:0}).format(value);const c=el('article',undefined,'card');c.append(el('div',formatted,'number'),el('p',label));grid.append(c);}if(data.coins?.available!=null)grid.append(card('Coins',new Intl.NumberFormat().format(data.coins.available)));view.append(el('p','Rank: '+(data.account?.rank||'Not available')));}
 if(kind==='account'&&data.crowns)grid.append(card('Crowns',new Intl.NumberFormat().format(data.crowns.available)+(data.crowns.owed?' · '+data.crowns.owed+' to restore after a refund':'')));
 view.append(grid.children.length?grid:el('div','Nothing to show yet. Your progress appears here after your next adventure.','empty'));
 }catch(e){view.append(el('div',e.message,'empty'));}}
