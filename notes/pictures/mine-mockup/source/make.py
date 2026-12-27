import sys,json
sys.stdout.reconfigure(encoding='utf8')
D='src/main/resources/Common/UI/Custom/EterniaMod/'
T,M,P,A='$T.@Text','$T.@Muted','$T.@Primary','$T.@Accent'
# ---------------------------------------------------------------- the numbers, all from one small model
LV=64; ORE=18
up={'speed':(22,.05),'lucky':(12,.02),'cart':(16,.05),'big':(14,.05)}
mult=1
for l,s in up.values(): mult*=1+l*s
PUR=(10,.05); purity=1+PUR[0]*PUR[1]
talent=1.3*1.4; extra=1+.04+.02+.025
ores=[('Copper',1,31,9),('Iron',2,26,7),('Silver',3,21,8),('Thorium',4,12,4)]
locked=[('Cobalt',75),('Gold',100),('Adamantite',150)]
base=LV*ORE
def orerate(p,s,v): return base/4*p*(1+.04*s)*(1+.01*v)*mult*purity*talent*extra
OR={n:orerate(p,s,v) for n,p,s,v in ores}
R=sum(OR.values())
def fmt(v):
    for d,u in ((1e9,'B'),(1e6,'M'),(1e3,'K')):
        if v>=d:
            x=v/d; return (f'{x:.0f}' if x>=100 else f'{x:.1f}' if x>=10 else f'{x:.2f}')+u
    return f'{v:.0f}'
def gain(k):
    l,s=up[k]; return R*s/(1+l*s)
def hm(m): m=round(m); return f'{m//60}h {m%60:02d}m' if m>=60 else f'{m}m'
CAP=11*60+20; FILL=.78
# ---------------------------------------------------------------- markup helpers
def lab(t,h=22,size=15,col=T,bold=False,al='',b=0,sec=False,wrap=False,w=0,flex=False):
    a=([] if flex else [f'Height: {h}'])+([f'Bottom: {b}'] if b else [])+([f'Width: {w}'] if w else [])
    st=f'FontSize: {size}, TextColor: {col}, VerticalAlignment: Center'+(', RenderBold: true' if bold else '')+(f', HorizontalAlignment: {al}' if al else '')+(', FontName: "Secondary"' if sec else '')+(', Wrap: true' if wrap else '')
    return f'Label {{ {"FlexWeight: 1; " if flex else ""}{"Anchor: ("+", ".join(a)+"); " if a else ""}Text: "{t}"; Style: ({st}); }}\n'
def flex(t,**k): return lab(t,flex=True,**k)
def row(h,s,b=0,fw=False): return f'Group {{ {"FlexWeight: 1; " if fw else ""}Anchor: (Height: {h}{f", Bottom: {b}" if b else ""}); LayoutMode: Left;\n{s}}}\n'
def col(s,w=0,r=0):
    a=([f'Width: {w}'] if w else [])+([f'Right: {r}'] if r else [])
    return f'Group {{ {"" if w else "FlexWeight: 1; "}{"Anchor: ("+", ".join(a)+"); " if a else ""}LayoutMode: Top;\n{s}}}\n'
def gap(w): return f'Group {{ Anchor: (Width: {w}); }}\n'
def box(h,s,b=12,pad=16,lay='Top',surf='JournalInsetSurface',fw=False,r=0,gold=False):
    a=[f'Height: {h}']+([f'Bottom: {b}'] if b else [])
    return f'Group {{ {"FlexWeight: 1; " if fw else ""}Anchor: ({", ".join(a)}); Background: $T.@{surf}; Padding: (Full: {pad}); LayoutMode: {lay};{" OutlineSize: 2; OutlineColor: #d8b66b;" if gold else ""}\n{s}}}\n'+(gap(r) if r else '')
def tile(item,s=52,r=14,gold=False,top=0,pic=False):
    p=max(4,s//10); inn=f'Group {{ Anchor: (Width: {s-2*p}, Height: {s-2*p}); Background: "{item}"; }}' if pic else f'ItemIcon {{ Anchor: (Width: {s-2*p}, Height: {s-2*p}); ItemId: "{item}"; }}'
    return f'Group {{ Anchor: (Width: {s}, Height: {s}, Right: {r}{f", Top: {top}" if top else ""}); Background: $T.@IconTile{"Primary" if gold else ""}Surface; Padding: (Full: {p}); {inn} }}\n'
def kick(l,r='',b=8,h=24): return row(h,f'Label {{ FlexWeight: 1; Text: "{l}"; Style: $T.@CodexKickerStyle; }}\n'+(lab(r,h,14,M,al='End') if r else ''),b)
def bar(v,kind='Accent',h=16,b=0,t=0): return f'Group {{ Anchor: (Height: {h}{f", Bottom: {b}" if b else ""}{f", Top: {t}" if t else ""}); Background: #0b1518; ProgressBar {{ Value: {v:.3f}; BarTexturePath: "Theme/Surfaces/Bar{kind}.png"; }} }}\n'
def btn(t,prim=True,h=44,w=0,r=0,fw=False,dis=False,b=0):
    a=[f'Height: {h}']+([f'Width: {w}'] if w else [])+([f'Right: {r}'] if r else [])+([f'Bottom: {b}'] if b else [])
    return f'$T.@{"" if prim else "Secondary"}TextButton {{ {"FlexWeight: 1; " if fw else ""}Anchor: ({", ".join(a)}); Text: "{t}";{" Disabled: true;" if dis else ""} }}\n'
SP='Group { FlexWeight: 1; }\n'
COIN='Icons/coins.png'
def pic(p,s,r=8,t=0): return f'Group {{ Anchor: (Width: {s}, Height: {s}, Right: {r}{f", Top: {t}" if t else ""}); Background: "{p}"; }}\n'
def cost(c,h=42,fw=True,w=0):
    size=f'Anchor: (Height: {h}{f", Width: {w}" if w else ""});'
    return f'Button {{ {"FlexWeight: 1; " if fw else ""}{size} Style: (Default: (Background: $T.@PrimarySurface), Hovered: (Background: $T.@PrimaryHoverSurface), Pressed: (Background: $T.@PrimaryPressedSurface)); LayoutMode: Center; {pic(COIN,20,8,h//2-10)}{lab(c,h,16,"#142528",True)} }}\n'
def upg(item,name,lv,text,price,g,g2,h,r=0,wide=False):
    s=row(52,tile(item,52,12)+col(lab(name,28,17,T,True)+lab(f'Level {lv}',22,14,A,True)))
    s+=lab(text,44 if not wide else 28,14,M,wrap=True)+SP
    s+=row(42,cost(price)+col(lab(g,22,15,P,True,'End')+lab(g2,20,13,M,al='End'),w=96))
    return box(h,s,0,14,fw=True,r=r)
def buyrow(title):
    def b(t,sel): return f'Button {{ Anchor: (Width: 54, Height: 32, Left: 4); Style: $T.@{"SideTabSelectedStyle" if sel else "DeskTileStyle"}; Label {{ Anchor: (Full: 0); Text: "{t}"; Style: (FontSize: 14, TextColor: {P if sel else M}, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }} }}\n'
    return row(32,f'Label {{ FlexWeight: 1; Text: "{title}"; Style: $T.@CodexKickerStyle; }}\n'+lab('Buy',32,14,M)+b('1',True)+b('10',False)+b('Max',False),10)
CH=206
# ---------------------------------------------------------------- the tabs
def mine(full=False):
    left=kick('Mine level')
    lv=row(92,tile('Ore_Thorium',92,18,True)+col(lab(f'Level {LV}',44,32,T,True,sec=True)+lab(f'Digs {base:,} ore a minute before upgrades',24,15,M)+lab(f'Next level: +{ORE} ore a minute',24,15,A,True)),16)
    lv+=row(52,cost('Level up for 1.84M',52)+f'Group {{ Anchor: (Width: 120); LayoutMode: Top; {lab("+"+fmt(R/LV),26,17,P,True,"End")}{lab("a minute",22,13,M,al="End")} }}\n',18)
    lv+=row(34,flex('Cobalt opens at level 75',size=15,bold=True)+lab('11 levels to go',34,14,M)+'ItemIcon { Anchor: (Width: 32, Height: 32, Left: 10); ItemId: "Ore_Cobalt"; }\n',4)+bar((64-50)/25,'Primary',12)
    left+=box(304,lv,18,18)+buyrow('Mine upgrades')
    left+=row(CH,upg('Tool_Pickaxe_Thorium','Mining Speed',22,'Miners dig faster.','1.12M','+'+fmt(gain('speed')),'a minute',CH,12)+upg('Rock_Gem_Diamond','Lucky Strike',12,'A chance for double ore.','640K','+'+fmt(gain('lucky')),'a minute',CH),12)
    left+=row(CH,upg('Rail','Faster Cart',16,'Loads reach the top sooner.','905K','+'+fmt(gain('cart')),'a minute',CH,12)+upg('Rail_Kart','Bigger Cart',14,'More ore in every load.','780K','+'+fmt(gain('big')),'a minute',CH))
    load=R*CAP; val=load*(1 if full else FILL)
    right=kick('Furnace')
    f=row(92,tile('Bench_Furnace',92,18,True)+col(row(44,flex('Full' if full else f'{FILL:.0%} full',size=32,bold=True,sec=True,col=P if full else T)+(lab('+10%',44,24,P,True) if full else ''))+lab('Every ingot is ready to sell' if full else f'Full in {hm(CAP*(1-FILL))}',24,15,M)+lab(f'Holds {hm(CAP)} of mining',24,15,A,True)),16)
    f+=bar(1 if full else FILL,'Primary' if full else 'Accent',30,14)
    if full:
        f+=btn(f'Sell full load for {fmt(val*1.1)}',True,56,b=12)+row(48,tile('Ore_Thorium',44,12)+col(lab('New ore is selling raw at half price',24,15,P,True)+lab(f'{fmt(R/2)} a minute goes straight to your coins',22,14,M)))
    else:
        f+=btn(f'Sell now for {fmt(val)}',False,56,b=12)+row(48,tile('Ingredient_Bar_Gold',44,12)+col(lab(f'A full load pays 10% more: {fmt(load*1.1)}',24,15,P,True)+lab('After that, new ore sells raw at half price',22,14,M)))
    right+=box(304,f,18,18)+buyrow('Furnace upgrades')
    right+=row(CH,upg('Bench_Furnace','Bigger Furnace',9,'Holds ingots for longer. It also grows with your mine.','720K','+20m','of mining',CH,12)+upg('Ingredient_Bar_Thorium','Ingot Purity',10,'Every ingot sells for more.','1.31M','+'+fmt(R*.05/purity),'a minute',CH),12)
    mix=kick('In the furnace','Ingots by value',10)
    mix+=row(110,''.join(f'Group {{ FlexWeight: 1; LayoutMode: Top; Group {{ Anchor: (Height: 52); LayoutMode: Center; {tile("Ingredient_Bar_"+n,52,0)} }} {lab(n,26,15,T,True,"Center")}{lab(fmt(OR[n]*CAP*(1 if full else FILL)),24,15,P,True,"Center")} }}\n' for n,*_ in ores))
    right+=box(CH,mix,0)
    return col(left)+gap(18)+col(right)
def oretab():
    def card(n,p=0,s=0,v=0,sel=False,vein=False,at=0,r=0):
        h=182
        if at: inn=row(60,tile('Ore_'+n,60,14)+col(lab(n,32,19,M,True)+lab(f'Opens at level {at}',24,14,M)))+SP+row(24,pic('Icons/lock.png',20,10,2)+lab(f'{at-LV} levels to go',24,14,M))
        else: inn=row(60,tile('Ore_'+n,60,14,sel)+col(lab(n,32,19,P if sel else T,True)+lab(f'{fmt(OR[n]*(3 if vein else 1))} a minute',24,15,P if vein else A,True))+(f'Group {{ Anchor: (Width: 62, Height: 24, Top: 4); Background: #d8b66b; {lab("VEIN",24,13,"#142528",True,"Center")} }}\n' if vein else ''))+SP+row(24,lab(f'Mining {s}',24,14,M,w=110)+lab(f'Vein Finder {v}',24,14,M))+bar(min(1,OR[n]/max(OR.values())),'Accent',8,t=8)
        return f'Button {{ FlexWeight: 1; Anchor: (Height: {h}); Style: $T.@{"SideTabSelectedStyle" if sel else "DeskTileStyle"}; Padding: (Full: 16); LayoutMode: Top;\n{inn}}}\n'+(gap(r) if r else '')
    c=[card(n,p,s,v,n=='Thorium',n=='Silver',r=0 if i%2 else 12) for i,(n,p,s,v) in enumerate(ores)]+[card(n,at=a,r=0 if i%2 else 12) for i,(n,a) in enumerate(locked)]
    c.append(f'Group {{ FlexWeight: 1; Anchor: (Height: 182); Padding: (Full: 16); LayoutMode: Middle; {lab("Every open ore is mined at the same time. Press one to upgrade it.",70,15,M,al="Center",wrap=True)} }}\n')
    left=kick('Ores','4 of 7 open',12)+''.join(row(182,c[i]+c[i+1],12) for i in range(0,8,2))
    g=OR['Thorium']
    right=kick('Chosen ore',b=12)+box(108,tile('Ore_Thorium',76,18,True)+col(lab('Thorium',40,28,T,True,sec=True)+lab(f'{fmt(g)} a minute',26,15,A,True)),16,16,'Left')
    right+=buyrow('Thorium upgrades')
    right+=row(CH,upg('Tool_Pickaxe_Thorium','Efficient Mining',12,'Dig Thorium faster.','1.46M','+'+fmt(g*.04/(1+.04*12)),'a minute',CH,12)+upg('Deco_Lantern','Vein Finder',4,'Find Thorium veins more often.','380K','+'+fmt(g*.01/(1+.01*4)),'a minute',CH),20)
    right+=kick('Active veins','1 running now',12)
    right+=box(116,tile('Ore_Silver',76,16,True)+col(row(30,flex('Silver vein',size=19,bold=True)+lab('3x ore',30,18,P,True))+row(24,flex('3m 12s left',size=15,col=M)+lab(f'+{fmt(OR["Silver"]*2)} a minute',24,15,A,True),10)+bar(.64,'Primary',12)),12,20,'Left')
    right+=box(136,row(44,tile('Ore_Copper',40,8)+tile('Ore_Iron',40,8)+tile('Ore_Thorium',40,14)+flex('Listening for more veins',size=16,bold=True),8)+lab('While you are away, veins are paid as part of your rate, so you never miss out.',46,15,M,wrap=True),0,18)
    return col(left)+gap(18)+col(right)
def hand():
    E=120+5*6; rec=6/(1+.05*6); have=96; costE=6; sw=E//costE
    swing=R*90/sw
    left=kick('Your energy',b=10,h=32)
    e=row(92,tile('Tool_Pickaxe_Iron',92,18,True)+col(row(50,lab(str(have),50,44,P,True,sec=True)+lab(f'  of {E}',50,20,M,True))+lab(f'Full in {hm((E-have)*rec)}',24,15,M)),16)+bar(have/E,'Accent',30,18)
    e+=row(26,''.join(flex(f'{n}',size=15,col=c,bold=bo,**({'al':'End'} if i else {})) for i,(n,c,bo) in enumerate([('Swings ready',M,False),(f'{have//costE}',T,True)])),6)
    for a,b in [('Each swing uses',f'{costE} energy'),('Energy comes back',f'1 every {int(rec)}m {round(rec%1*60):02d}s'),('Empty to full',hm(E*rec))]:
        e+=row(26,flex(a,size=15,col=M)+flex(b,size=15,bold=True,al='End'),6)
    left+=box(330,e,18,20)
    left+=kick('What it pays',b=12)
    left+=box(196,row(56,pic(COIN,44,14,6)+col(lab(fmt(swing),32,26,P,True,sec=True)+lab('Silver Coins a swing',22,14,M)),12)+row(26,flex('A full bar is worth',size=15,col=M)+flex(fmt(swing*sw),size=15,bold=True,al='End'),4)+row(26,flex('That is about',size=15,col=M)+flex('1h 30m of mining',size=15,bold=True,al='End'),4)+row(26,flex('Paid',size=15,col=M)+flex('Straight to your coins',size=15,bold=True,al='End')),18,18)
    left+=box(104,tile('Ore_Copper',64,16)+col(lab('Swing at your mine shaft',32,17,T,True)+lab('Walk up to the ore and hit it.',26,15,M)),0,18,'Left')
    H=240
    right=buyrow('Hand mining upgrades')
    right+=row(H,upg('Potion_Regen_Stamina','More Energy',6,'Your bar holds more.','410K','+5','energy',H,12)+upg('Food_Bread','Recovery',6,'Energy comes back faster.','520K','+5%','faster',H),14)
    right+=row(H,upg('Tool_Pickaxe_Cobalt','Swing Speed',9,'Less time between swings.','300K','+4%','faster',H,12)+upg('Ore_Gold','More Ore',8,'Every swing brings up more.','690K','+'+fmt(swing*.05/1.4),'a swing',H),14)
    right+=row(H,upg('Rock_Gem_Diamond','Lucky Swing',5,'A chance for double ore.','450K','+2%','chance',H,12)+f'Group {{ FlexWeight: 1; Anchor: (Height: {H}); Padding: (Full: 20); LayoutMode: Middle; {lab("More Energy lets you visit less often. Recovery gives you more swings each day.",100,15,M,al="Center",wrap=True)} }}\n')
    return col(left,w=460,r=18)+col(right)
def rewards():
    def o(item,name,d,g,done,rw):
        return box(92,tile(item,60,14,done)+col(row(28,flex(name,size=17,bold=True,col=P if done else T)+lab('Done' if done else f'{d} of {g}',28,15,P if done else M,True))+bar(d/g,'Primary' if done else 'Accent',10,8,2)+lab(rw,20,14,M)),10,16,'Left')
    pay=fmt(R*30)
    left=kick('Orders today','New ones in 6h 40m',12)+o('Bench_Furnace','Sell a full furnace',1,1,True,'Paid '+pay)+o('Tool_Pickaxe_Thorium','Buy 10 upgrades',7,10,False,'Pays '+pay)+o('Ore_Copper','Swing 20 times by hand',9,20,False,'Pays '+pay)
    left+='Group { Anchor: (Height: 8); }\n'+kick('Extra bonuses','+8.5% in total',12)
    def b(i,n,t,v,ispic=False): return box(72,tile(i,44,14,pic=ispic)+col(lab(n,24,16,T,True)+lab(t,20,14,M))+lab(v,44,20,A,True,'End',w=90),8,14,'Left')
    left+=b('Icons/members.png','Visits','2 mines visited, 16h 21m left','+4%',True)+b('Icons/StatsTime.png','Online','3h 12m left today','+2%',True)+b('Icons/ledger.png','Album','5 of 12 finds kept','+2.5%',True)
    left+='Group { Anchor: (Height: 8); }\n'+box(136,row(56,tile('Icons/crown.png',52,14,True,pic=True)+col(lab('18th best miner this season',28,17,T,True)+lab('3.12B Silver Coins earned',22,14,M)),12)+row(24,flex('Next: 17th place',size=15,col=M)+lab('240M to go',24,15,T,True),6)+bar(.71,'Primary',10),0,16)
    right=kick('Talents','Next pick at level 75',12)
    def t(i,n,x): return box(76,tile(i,48,14,True)+col(lab(n,26,16,T,True)+lab(x,22,14,M)),8,14,'Left')
    right+=t('Rail_Kart','Wide Tunnels','The mine makes 30% more ore')+t('Ingredient_Bar_Silver','Lucky Pick','Rare finds are worth three times as much')+t('Wood_Fir_Trunk','Sturdy Props','The mine makes 40% more ore')
    right+=btn('Change talents',False,44,b=20)
    right+=kick('Album','5 of 12 found',12)
    fs=[('Deco_Lantern','Lost Lantern'),('Deco_Bucket','Old Bucket'),('Rail_Kart','Runaway Cart'),('Ingredient_Bar_Silver','Silver Nugget'),('Ingredient_Bar_Bronze','Old Bronze')]
    def f(i):
        if i<len(fs): return f'Group {{ FlexWeight: 1; LayoutMode: Top; Group {{ Anchor: (Height: 72); LayoutMode: Center; {tile(fs[i][0],72,0,True)} }} {lab(fs[i][1],26,13,T,True,"Center")} }}\n'
        return f'Group {{ FlexWeight: 1; LayoutMode: Top; Group {{ Anchor: (Height: 72); LayoutMode: Center; Group {{ Anchor: (Width: 72, Height: 72); Background: $T.@IconTileSurface; {lab("?",72,28,M,True,"Center",sec=True)} }} }} {lab("Not found yet",26,13,M,al="Center")} }}\n'
    right+=box(366,''.join(row(100,''.join(f(r*4+i) for i in range(4)),14 if r<2 else 0) for r in range(3)),0,20)
    return col(left)+gap(18)+col(right)
# ---------------------------------------------------------------- the chat, drawn like the real chat dock
CC={'server':'#c9d3cb','world':'#85c5b3','party':'#8fb8e8','guild':'#d8b66b','nearby':'#a9d18e'}
LINES=[('guild','Tamsin','morning everyone :leaf:'),('server','Wren','how do I open cobalt?'),('server','Mossy','anyone selling thorium bars?'),('guild','Tamsin','guild hall roof is done, come look :star:'),('server','Bracken','just hit level 50 on my mine :crown:'),('server','Mossy','nice! what did you upgrade first'),
('server','Bracken','lucky strike, then the big furnace'),('nearby','Pell','love your lanterns by the way'),('guild','Orrin','boss run in ten minutes, need two more :sword:'),('server','Wren','my furnace is full again, brb selling'),('nearby','Pell','visited your mine, enjoy the bonus :smile:')]
def chat():
    def word(t,c='#f0e8d5',b=False): return f'Label {{ Anchor: (Height: 22, Right: 5); Text: "{t}"; Style: (FontSize: 15, TextColor: {c}, VerticalAlignment: Center{", RenderBold: true" if b else ""}); }}\n'
    def p(n): return f'Group {{ Anchor: (Width: 18, Height: 18, Right: 6, Top: 2); Background: "Chat/{n}.png"; }}\n'
    o=''
    for ch,who,t in LINES:
        o+=f'Group {{ Anchor: (Bottom: 6); LayoutMode: LeftWrap; {p("Channel_"+ch)}{word(who+":",CC[ch] if ch!="server" else "#d8b66b",True)}'+''.join(p('Emote_'+w[1:-1]) if w.startswith(':') else word(w) for w in t.split())+'}\n'
    tabs=''.join(f'Group {{ Anchor: (Height: 36, Right: 4); Padding: (Horizontal: 10); LayoutMode: Left; Background: PatchStyle(TexturePath: "Chat/DockTab{"Active" if c=="server" else ""}.png", Border: 12); Group {{ Anchor: (Width: 18, Height: 18, Right: 6, Top: 9); Background: "Chat/Channel_{c}.png"; }} Label {{ Anchor: (Height: 36); Text: "{c.capitalize()}"; Style: (FontSize: 14, TextColor: {k}, RenderBold: true, VerticalAlignment: Center); }} }}\n' for c,k in CC.items())
    return f'''Group {{ Anchor: (Left: 40, Bottom: 250, Width: 540, Height: 430); LayoutMode: Top;
Group {{ Anchor: (Height: 36); LayoutMode: Left; {tabs}}}
Group {{ FlexWeight: 1; Anchor: (Top: 2, Bottom: 6); Background: PatchStyle(TexturePath: "Chat/DockLog.png", Border: 12); Padding: (Full: 12); LayoutMode: Bottom;
{o}}}
Group {{ Anchor: (Height: 50); Background: PatchStyle(TexturePath: "Chat/DockInput.png", Border: 12); Padding: (Horizontal: 8, Vertical: 7); LayoutMode: Left;
Group {{ Anchor: (Height: 28, Right: 10, Top: 4); Padding: (Horizontal: 12); Background: PatchStyle(TexturePath: "Chat/Chip_server.png", Border: 12); Label {{ Anchor: (Height: 28); Text: "Server"; Style: (FontSize: 13, TextColor: #101e22, RenderBold: true, VerticalAlignment: Center); }} }}
{flex("Type a message",size=16,col=M)}
Group {{ Anchor: (Width: 42, Height: 36, Right: 6); Background: PatchStyle(TexturePath: "Chat/DockTile.png", Border: 12); Group {{ Anchor: (Width: 24, Height: 24, Left: 9, Top: 6); Background: "Chat/Emote_smile.png"; }} }}
$T.@TextButton {{ Anchor: (Width: 86, Height: 36); Text: "Send"; }}
}}
}}
'''
TABS=['Mine and furnace','Ores','Hand mining','Rewards']; TI=['Rail_Kart','Ore_Thorium','Tool_Pickaxe_Iron','Ingredient_Bar_Gold']
def page(sel,body,full=False):
    vein=sel==1
    def stat(k,v,c=T,w=0): return f'Group {{ {"FlexWeight: 1; " if not w else ""}{f"Anchor: (Width: {w}); " if w else ""}LayoutMode: Middle; {lab(k,20,13,M,al="Center")}{lab(v,38,25,c,True,"Center",sec=True)} }}\n'
    head=tile('Ore_Thorium',68,14,True,20)+f'Group {{ Anchor: (Width: 190); LayoutMode: Middle; {lab("Mine Shaft",36,26,T,True,sec=True)}Label {{ Anchor: (Height: 22); Text: "Miner, level {LV}"; Style: $T.@CodexKickerStyle; }} }}\n'
    head+=stat('Selling raw ore' if full else 'Rate with a silver vein' if vein else 'Production rate',f'{fmt(R/2 if full else R+2*OR["Silver"] if vein else R)} / min',P)+stat('Silver Coins on hand','21.4M')+stat('Earned this season','3.12B')+stat('Rank','18',A,90)
    head+='Group { Anchor: (Width: 14); }\n$T.@CodexClose { Anchor: (Width: 44, Height: 44, Top: 32); }\n'
    tabs=''
    for i,t in enumerate(TABS):
        on=i==sel
        dot=f'Group {{ Anchor: (Width: 10, Height: 10, Left: 10, Top: 23); Background: #d8b66b; }}\n' if (i==0 and full and not on) else ''
        tabs+=f'Button {{ FlexWeight: 1; Anchor: (Height: 56); LayoutMode: Center; Style: $T.@NavTab{"Active" if on else ""}Style; ItemIcon {{ Anchor: (Width: 30, Height: 30, Right: 10, Top: 13); ItemId: "{TI[i]}"; }} Label {{ Anchor: (Height: 54); Text: "{t}"; Style: (FontSize: 17, TextColor: {P if on else M}, RenderBold: true, VerticalAlignment: Center); }} }}\n'
    return f'''$T = "Theme/Citadel.ui";
Group {{ Anchor: (Full: 0);
Group {{ Anchor: (Full: 0); Background: "MineMock/world.png"; }}
{chat()}Group {{ Anchor: (Left: 620, Right: 24, Top: 20, Bottom: 20); Background: #101e22(0.97); }}
Group {{ Anchor: (Left: 620, Right: 24, Top: 20, Bottom: 20); Background: "Theme/Surfaces/JournalVignette.png"; LayoutMode: Top;
Group {{ Anchor: (Height: 108); Background: $T.@JournalTopBarSurface; Padding: (Horizontal: 20); LayoutMode: Left;
{head}}}
Group {{ Anchor: (Height: 56); Background: $T.@JournalTopBarSurface; LayoutMode: Left;
{tabs}}}
Group {{ FlexWeight: 1; Padding: (Horizontal: 20, Top: 18, Bottom: 18); LayoutMode: Left;
{body}}}
}}
Group {{ Anchor: (Left: 620, Right: 24, Top: 20, Bottom: 20); OutlineSize: 2; OutlineColor: #d8b66b(0.45); }}
}}
'''
names={'1-mine-and-furnace':(0,mine(),False),'2-furnace-full':(0,mine(True),True),'3-ores':(1,oretab(),False),'4-hand-mining':(2,hand(),False),'5-rewards':(3,rewards(),False)}
for i,(k,(s,b,f)) in enumerate(names.items(),1): open(D+f'MineMock{i}.ui','w',encoding='utf8',newline='\n').write(page(s,b,f))
print('rate',fmt(R),'per min; load',fmt(R*CAP),{k:fmt(v) for k,v in OR.items()})
