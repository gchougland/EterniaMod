import express from 'express';import session from 'express-session';import connectPg from 'connect-pg-simple';import crypto from 'node:crypto';import path from 'node:path';
import {root} from './config.js';import {createOidc,isAdmin,regenerate,saveSession,UUID} from './auth.js';import {createBridge,FIXTURE_UUID} from './bridge.js';import {createCatalog} from './catalog.js';import {createRenderQueue} from './render-queue.js';import {route,requireUser,requireAdmin,HttpError,errorHandler} from './errors.js';
import {mountTebexRelay} from './tebex-relay.js';import {mountGameSync,mountUploadedArt,publicSeasons} from './game-sync.js';import {exportNativeBundle} from './native-export.js';
import {createHeadless} from './tebex-headless.js';import {mountTebexCheckout} from './tebex-checkout.js';
import {canonicalHost} from './canonical-host.js';import {mountPlayersOnline} from './players-online.js';
export function createApp(cfg,repo){
 const app=express(),oidc=createOidc(cfg),bridge=createBridge(cfg),catalog=createCatalog(repo),queue=createRenderQueue(cfg,repo,catalog);
 app.disable('x-powered-by');if(cfg.production)app.set('trust proxy',1);
 app.use(canonicalHost(cfg));
 app.use((req,res,next)=>{res.set({'X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer','X-Frame-Options':'DENY','Content-Security-Policy':"default-src 'self'; script-src 'self' 'unsafe-inline' https://js.tebex.io; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https://*.tebex.io; connect-src 'self' https://*.tebex.io; frame-src https://*.tebex.io; object-src 'none'; base-uri 'self'; frame-ancestors 'none'"});next();});
 mountTebexRelay(app,cfg);mountGameSync(app,cfg,catalog,queue);
 // Public artwork, fonts and page shells never need a session database lookup.
 for(const folder of ['assets','fonts','icons','js','media'])app.use('/'+folder,express.static(path.join(root,'web',folder),{dotfiles:'deny'}));
 mountUploadedArt(app,catalog,queue);
 for(const file of ['styles.css','theme.css'])app.get('/'+file,(req,res)=>res.sendFile(path.join(root,'web',file)));
 for(const page of ['/','/about','/rules','/account','/owned','/seasons','/store'])app.get(page,(req,res)=>res.sendFile(path.join(root,'web/index.html')));
 app.get('/api/v1/realm-rules',(req,res)=>res.sendFile(path.join(root,'config/realm-rules.json')));
 app.get('/api/v1/health',(req,res)=>res.json({status:'ok'}));
 mountPlayersOnline(app,bridge);

 const Store=connectPg(session);app.use(session({name:'eternia.sid',secret:cfg.secret,resave:false,saveUninitialized:false,store:cfg.fixtures?undefined:new Store({pool:repo.pool,schemaName:'eternia_web',tableName:'sessions',createTableIfMissing:false}),cookie:{httpOnly:true,sameSite:'lax',secure:cfg.production,maxAge:7*86400000}}));
 app.use((req,res,next)=>{if(req.session.user)req.session.user.admin=(cfg.fixtures&&req.session.user.fixture===true)||isAdmin(cfg,req.session.user);next();});
 app.use(express.json({limit:'12mb'}));
 app.use((req,res,next)=>{if(['GET','HEAD','OPTIONS'].includes(req.method))return next();if(req.get('Origin')&&req.get('Origin')!==cfg.baseUrl)return res.status(403).json({error:'Unexpected request origin'});
 const token=req.get('X-CSRF-Token');if(!token||!req.session.csrf||token!==req.session.csrf)return res.status(403).json({error:'Invalid form token. Reload the page.'});next();});

 app.get('/api/me',(req,res)=>{req.session.csrf??=crypto.randomBytes(24).toString('hex');res.set('Cache-Control','no-store').json({user:req.session.user||null,csrf:req.session.csrf,authConfigured:oidc.enabled,fixtures:cfg.fixtures});});
 app.get('/auth/login',route(async(req,res)=>{const start=await oidc.start();req.session.oidc={...start.pending,returnTo:req.query.returnTo==='store'?'/store':'/account'};await saveSession(req);res.redirect(start.url);}));
 app.get('/auth/callback',route(async(req,res)=>{const pending=req.session.oidc;delete req.session.oidc;await saveSession(req);const user=await oidc.finish(req.query,pending);await regenerate(req);req.session.user=user;await saveSession(req);res.redirect(pending?.returnTo==='/store'?'/store':'/account');}));
 app.post('/auth/logout',route(async(req,res)=>{await new Promise((resolve,reject)=>req.session.destroy(e=>e?reject(e):resolve()));res.clearCookie('eternia.sid');res.json({ok:true});}));
 if(cfg.fixtures)app.post('/api/dev/login',route(async(req,res)=>{if(!['127.0.0.1','::1','::ffff:127.0.0.1'].includes(req.socket.remoteAddress))throw new HttpError(403,'Local fixture login only');await regenerate(req);req.session.user={uuid:FIXTURE_UUID,name:'Local Explorer',admin:true,fixture:true};await saveSession(req);res.json({ok:true});}));
 app.get('/api/account',requireUser,route(async(req,res)=>res.set('Cache-Control','no-store').json(await bridge.getOverview(req.session.user.uuid))));
 mountTebexCheckout(app,cfg,createHeadless(cfg),bridge,()=>publicSeasons(catalog));
 app.get('/api/admin/content',requireAdmin,route(async(req,res)=>res.json((await catalog.list()).map(({prefab,...rest})=>rest))));
 app.post('/api/admin/exports/native',requireAdmin,route(async(req,res)=>{
  const keys=req.body.contentKeys;if(!Array.isArray(keys)||!keys.length||keys.length>100||keys.some(k=>!UUID.test(k))||new Set(keys).size!==keys.length)throw new HttpError(400,'Choose 1–100 unique revision keys');
  const records=await Promise.all(keys.map(k=>catalog.get(k)));if(records.some(r=>!r))throw new HttpError(404,'Revision not found');
  const bundle=exportNativeBundle(records,await queue.nativeImages(records));res.set({'Cache-Control':'no-store','Content-Type':'application/gzip','Content-Disposition':'attachment; filename="eternia-native-catalog.tar.gz"'}).send(bundle.bytes);
 }));
 app.post('/api/admin/content/validate',requireAdmin,route(async(req,res)=>res.json(catalog.validate(req.body))));
 app.post('/api/admin/content',requireAdmin,route(async(req,res)=>res.status(201).json(await catalog.import(req.body,req.session.user.uuid))));
 app.get('/api/admin/content/:key',requireAdmin,route(async(req,res)=>{if(!UUID.test(req.params.key))throw new HttpError(400,'Invalid revision key');const value=await catalog.get(req.params.key);if(!value)throw new HttpError(404,'Revision not found');res.json(value);}));
 app.get('/api/admin/content/:key/prefab',requireAdmin,route(async(req,res)=>{if(!UUID.test(req.params.key))throw new HttpError(400,'Invalid revision key');const value=await catalog.get(req.params.key);if(!value?.prefab)throw new HttpError(404,'Prefab not found');res.json(value.prefab);}));
 app.get('/api/admin/renders',requireAdmin,route(async(req,res)=>res.json(await queue.list())));
 app.post('/api/admin/renders',requireAdmin,route(async(req,res)=>{if(!UUID.test(req.body.contentKey||''))throw new HttpError(400,'Invalid revision key');res.status(202).json(await queue.enqueue(req.body.contentKey,req.body.mode,req.session.user.uuid));}));
 app.post('/api/admin/renders/:id/retry',requireAdmin,route(async(req,res)=>{if(!UUID.test(req.params.id))throw new HttpError(400,'Invalid job ID');res.json(await queue.retry(req.params.id));}));
 app.get('/api/admin/renders/:id/image',requireAdmin,route(async(req,res)=>{if(!UUID.test(req.params.id))throw new HttpError(400,'Invalid job ID');const job=await queue.get(req.params.id);if(job?.status!=='complete')throw new HttpError(404,'Image not ready');res.sendFile(queue.outputPath(req.params.id));}));
 const rendererGate=(req,res,next)=>queue.auth(req.get('X-Eternia-Render'))?next():res.status(403).end();
 const assetGate=(req,res,next)=>req.session?.user?.admin||queue.auth(req.get('X-Eternia-Render'))?next():res.status(403).end();
 app.get('/internal/render',rendererGate,(req,res)=>res.sendFile(path.join(root,'web/admin/render.html')));
 app.get('/internal/prefab/:key',rendererGate,route(async(req,res)=>{if(!UUID.test(req.params.key)||!queue.auth(req.get('X-Eternia-Render'),req.params.key))throw new HttpError(403,'Render not authorized');res.json((await catalog.get(req.params.key)).prefab);}));
 app.use('/prefab-viewer',assetGate,express.static(path.join(root,'web/prefab-viewer'),{dotfiles:'deny'}));
 app.use('/hytale-assets',assetGate,express.static(cfg.assetsDir,{dotfiles:'deny'}));
 app.use('/vendor/three',assetGate,express.static(path.join(root,'node_modules/three'),{dotfiles:'deny'}));
 app.get('/admin',requireAdmin,(req,res)=>res.sendFile(path.join(root,'web/admin/index.html')));
 // Analytics CSVs for the business side. The game builds them; the website only checks the request and hands over the file.
 const REPORTS=['daily','weekly','monthly','players','shop_items','category_spending','tebex_purchases'],DAY=/^\d{4}-\d{2}-\d{2}$/;
 app.get('/api/admin/analytics/:report',requireAdmin,route(async(req,res)=>{
  const report=String(req.params.report).replace(/\.csv$/,''),from=String(req.query.from||''),to=String(req.query.to||'');
  if(!REPORTS.includes(report))throw new HttpError(404,'Unknown report');
  if(!DAY.test(from)||!DAY.test(to)||Number.isNaN(Date.parse(from+'T00:00:00Z'))||Number.isNaN(Date.parse(to+'T00:00:00Z')))throw new HttpError(400,'Dates must look like 2026-11-30');
  if(to<from)throw new HttpError(400,'The end date is before the start date.');
  const csv=await bridge.getAnalytics(report,from,to);
  res.set({'Content-Type':'text/csv; charset=utf-8','Content-Disposition':'attachment; filename="eternia-'+report+'-'+from+'-to-'+to+'.csv"','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}).send(csv);
 }));
 app.get('/admin/analytics',requireAdmin,(req,res)=>res.sendFile(path.join(root,'web/admin/analytics.html')));
 app.get('/admin/commerce',requireAdmin,(req,res)=>res.sendFile(path.join(root,'web/admin/commerce.html')));
 app.use('/admin',requireAdmin,express.static(path.join(root,'web/admin')));

 app.use(express.static(path.join(root,'web'),{index:false,dotfiles:'deny'}));
 app.use(errorHandler);
 return {app,queue,catalog};
}
