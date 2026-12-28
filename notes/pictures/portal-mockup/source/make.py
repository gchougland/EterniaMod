# Teleporter screen mockup. Run from the project folder: writes PortalMock1..4.ui and PortalMock/*.png beside the real
# pages, to be drawn with ui_render and then deleted. The land and every name and number are made up.
import os,math
from PIL import Image,ImageOps
S=os.path.join(os.path.dirname(os.path.abspath(__file__)),'art')
D='src/main/resources/Common/UI/Custom/EterniaMod/'
os.makedirs(D+'PortalMock',exist_ok=True)
MAP=Image.open(S+'/map.png'); from PIL import ImageDraw
def draw_star(name,fill,line):
    m=Image.new('RGBA',(160,160)); d=ImageDraw.Draw(m)
    p=[(80+(72 if i%2==0 else 31)*math.sin(i*math.pi/5),86-(72 if i%2==0 else 31)*math.cos(i*math.pi/5)) for i in range(10)]
    d.polygon(p,fill=fill); d.line(p+p[:2],fill=line,width=13,joint='curve'); m.resize((40,40),Image.LANCZOS).save(D+'PortalMock/'+name)
draw_star('star.png','#d8b66b','#d8b66b'); draw_star('starOff.png',None,'#b5c3b8')
T,M,P,A='$T.@Text','$T.@Muted','$T.@Primary','$T.@Accent'
PINK='#e6a0b8'
# key: name, owner, item, kind, note, x, y on the half size map, visits this week
Q={'market':("Bram's Market",'Bram','Ingredient_Bar_Gold','Shops','Food, ore and tools at fair prices. Ring the bell if I am out back.',810,297,214),
'farm':('Harvest Hollow','Tamsin','Food_Bread','Farms','Free bread for new players. Please replant what you pick.',634,243,167),
'port':('Tideport','Orrin','Rail','Towns','A growing harbour town. Empty houses waiting for neighbours.',1055,455,141),
'oasis':('Sunset Oasis','Cass','Potion_Regen_Stamina','Builds','A quiet bath house in the sand. Best seen at dusk.',513,108,122),
'forge':('Frost Forge','Pell','Bench_Furnace','Shops','Armour made to order while you warm up.',300,440,96),
'watch':('Goblin Watch','Wren','Weapon_Sword_Iron','Hunting','Right beside a goblin camp. Bring friends and food.',745,225,88),
'mine':('Highpeak Mine','Bracken','Tool_Pickaxe_Thorium','Mines','Open shafts down to the thorium. Mind your step.',540,594,73),
'grove':('Amber Grove','Mossy','Deco_Lantern','Builds','Lantern lit tree houses with a long rope walk.',430,600,61),
'bay':('Pearl Bay','Juniper','Rock_Gem_Diamond','Shops','Gems and rare finds, sold at the end of the pier.',500,265,54),
'rest':("Hunter's Rest",'Rook','Tool_Pickaxe_Iron','Hunting','Beds, a fire and deep woods on every side.',960,330,47),
'acre':('Mossy Acres','Fern','Wood_Fir_Trunk','Farms','Rows of crops to share and a big barn to visit.',130,65,39),
'spring':('Clearspring','Linnet','Bench_Alchemy','Towns','Six friends, one river and a very long bridge.',905,560,33),
'dock':('Lake Dock','You','Rail_Kart','Mines','My boathouse and the tunnel behind it.',640,470,18),
'copper':('Copper Hill','You','Ore_Copper','Mines','',700,640,4),
'home':("Tamsin's Garden",'Tamsin','Ore_Gold','Farms','',860,190,9)}
KIND={'Shops':'market','Farms':'plot','Towns':'housing','Builds':'palette','Hunting':'StatsCreature','Mines':'toolkit'}
# land picture: a few shared ones shipped with the mod, picked by the land the teleporter stands in
LAND={'plains':(760,330),'forest':(980,250),'desert':(520,60),'autumn':(790,400),'snow':(290,560),'mountain':(720,170),'coast':(560,300),'river':(640,250)}
WHERE={'market':'plains','farm':'river','port':'coast','oasis':'desert','forge':'snow','watch':'mountain','mine':'mountain','grove':'autumn','bay':'coast','rest':'forest','acre':'autumn','spring':'river','dock':'coast','copper':'forest','home':'snow'}
def dist(k): a,b=Q[k],Q['dock']; d=math.hypot(a[5]-b[5],a[6]-b[6])*4; return f'{d/1000:.1f}k blocks' if d>=1000 else f'{round(d,-1):.0f} blocks'
def cover(k,w,h):
    k=WHERE[k]; f=f'PortalMock/{k}{w}x{h}.png'
    if not os.path.exists(D+f):
        x,y=LAND[k][0]*2,LAND[k][1]*2; x=min(max(x,w//2),MAP.width-w//2); y=min(max(y,h//2),MAP.height-h//2)
        MAP.crop((x-w//2,y-h//2,x-w//2+w,y-h//2+h)).save(D+f)
    return f
def lab(t,h=22,size=15,col=T,bold=False,al='',b=0,sec=False,wrap=False,w=0,flex=False,top=False):
    a=([] if flex else [f'Height: {h}'])+([f'Bottom: {b}'] if b else [])+([f'Width: {w}'] if w else [])
    st=f'FontSize: {size}, TextColor: {col}, VerticalAlignment: {"Start" if top else "Center"}'+(', RenderBold: true' if bold else '')+(f', HorizontalAlignment: {al}' if al else '')+(', FontName: "Secondary"' if sec else '')+(', Wrap: true' if wrap else '')
    return f'Label {{ {"FlexWeight: 1; " if flex else ""}{"Anchor: ("+", ".join(a)+"); " if a else ""}Text: "{t}"; Style: ({st}); }}\n'
def flex(t,**k): return lab(t,flex=True,**k)
def row(h,s,b=0): return f'Group {{ Anchor: (Height: {h}{f", Bottom: {b}" if b else ""}); LayoutMode: Left;\n{s}}}\n'
def col(s,w=0): return f'Group {{ {"" if w else "FlexWeight: 1; "}{f"Anchor: (Width: {w}); " if w else ""}LayoutMode: Top;\n{s}}}\n'
def gap(w=0,h=0): return f'Group {{ Anchor: ({f"Width: {w}" if w else f"Height: {h}"}); }}\n'
SP='Group { FlexWeight: 1; }\n'
def tile(item,s=52,r=14,gold=False,top=0,pic=False):
    p=max(4,s//10); inn=f'Group {{ Anchor: (Width: {s-2*p}, Height: {s-2*p}); Background: "{item}"; }}' if pic else f'ItemIcon {{ Anchor: (Width: {s-2*p}, Height: {s-2*p}); ItemId: "{item}"; }}'
    return f'Group {{ Anchor: (Width: {s}, Height: {s}{f", Right: {r}" if r else ""}{f", Top: {top}" if top else ""}); Background: $T.@IconTile{"Primary" if gold else ""}Surface; Padding: (Full: {p}); {inn} }}\n'
def pic(p,s,r=8,t=0): return f'Group {{ Anchor: (Width: {s}, Height: {s}, Right: {r}{f", Top: {t}" if t else ""}); Background: "{p}"; }}\n'
def kick(l,r='',b=8,h=24): return row(h,f'Label {{ FlexWeight: 1; Text: "{l}"; Style: $T.@CodexKickerStyle; }}\n'+(lab(r,h,14,M) if r else ''),b)
def btn(t,prim=True,h=44,w=0,r=0,fw=False):
    a=[f'Height: {h}']+([f'Width: {w}'] if w else [])+([f'Right: {r}'] if r else [])
    return f'$T.@{"" if prim else "Secondary"}TextButton {{ {"FlexWeight: 1; " if fw else ""}Anchor: ({", ".join(a)}); Text: "{t}"; }}\n'
def place(l,t,w,h,s): return f'Group {{ Anchor: (Left: {l}, Top: {t}, Width: {w}, Height: {h}); {s} }}\n'
def field(t,h=46,w=0,r=0,ph=True): return f'Group {{ {"" if w else "FlexWeight: 1; "}Anchor: (Height: {h}{f", Width: {w}" if w else ""}{f", Right: {r}" if r else ""}); Background: $T.@InsetSurface; Padding: (Horizontal: 14); LayoutMode: Left; {lab(t,h,16,M if ph else T,not ph)} }}\n'
def chip(t,icon,on=False,w=118,h=42,r=8): return f'Button {{ Anchor: (Width: {w}, Height: {h}, Right: {r}); LayoutMode: Center; Style: $T.@{"SideTabSelectedStyle" if on else "DeskTileStyle"}; {pic("Icons/"+icon+".png",22,8,h//2-11) if icon else ""}{lab(t,h,15,P if on else T,True)} }}\n'
def star(on,s=34): # saved mark
    return f'Group {{ Anchor: (Full: 0); Background: #101e22(0.85); OutlineSize: 1; OutlineColor: {"#d8b66b" if on else "#5b746f"}; LayoutMode: Center; Group {{ Anchor: (Width: {s-14}, Height: {s-14}, Top: 7); Background: "PortalMock/star{"" if on else "Off"}.png"; }} }}'
HOW={'market':'Found','farm':'Friend','port':'Guild','oasis':'Found','forge':'Found','watch':'Guild','mine':'Friend','grove':'Found','bay':'Found','rest':'Guild','acre':'Friend','spring':'Found','home':'Friend'}
HC={'Found':'#d8b66b','Friend':'#8fb8e8','Guild':'#a9d18e'}
SAVED={'market','oasis','home'}
def scene(k,w,h,icon=76):
    q=Q[k]; s=f'Group {{ Anchor: (Full: 0); Background: "{cover(k,w,h)}"; }}\nGroup {{ Anchor: (Full: 0); Background: #101e22(0.18); }}\n'
    s+=place((w-icon)//2,(h-icon)//2,icon,icon,tile(q[2],icon,0,True))
    return s
def card(k,w=315,h=238,sel=False,action=False):
    q=Q[k]
    ih=h-(156 if action else 102)
    s=f'Group {{ Anchor: (Left: 0, Top: 0, Width: {w}, Height: {h}); Background: $T.@CodexCardSurface; }}\n'
    s+=place(4,4,w-8,ih,scene(k,w-8,ih))
    if q[1]!='You': s+=place(w-46,12,34,34,star(k in SAVED))
    s+=place(12,12,30,30,f'Group {{ Anchor: (Full: 0); Background: #101e22(0.85); Group {{ Anchor: (Width: 20, Height: 20, Left: 5, Top: 5); Background: "Icons/{KIND[q[3]]}.png"; }} }}')
    s+=place(16,ih+10,w-32,28,'LayoutMode: Left; '+flex(q[0],size=18,bold=True,col=P if sel else T))
    s+=place(16,ih+38,w-32,22,'LayoutMode: Left; '+flex(('by you' if w==408 else 'Your teleporter') if q[1]=='You' else 'by '+q[1],size=14,col=M)+lab('' if k=='dock' else dist(k),22,14,A,True))
    s+=place(16,ih+64,w-32,24,'LayoutMode: Left; '+pic('Icons/members.png',18,8,3)+flex(f'{q[7]} visits this week',size=14,col=M)+(lab(HOW[k],24,14,HC[HOW[k]],True) if k in HOW else ''))
    if action: s+=place(12,h-50,w-24,40,'LayoutMode: Left; '+action)
    if sel: s+=f'Group {{ Anchor: (Left: 0, Top: 0, Width: {w}, Height: {h}); OutlineSize: 2; OutlineColor: #d8b66b; }}\n'
    return f'Group {{ Anchor: (Width: {w}, Height: {h});\n{s}}}\n'
def fact(icon,v,t): return f'Group {{ FlexWeight: 1; LayoutMode: Top; Group {{ Anchor: (Height: 26); LayoutMode: Center; {pic("Icons/"+icon+".png",22,0,2)} }} {lab(v,28,18,T,True,"Center")}{lab(t,20,13,M,al="Center")} }}\n'
def detail(k,W=500,onmap=False):
    q=Q[k]; w=W-36
    s=f'Group {{ Anchor: (Height: 278, Bottom: 14);\n{scene(k,w,278,120)}Group {{ Anchor: (Full: 0); OutlineSize: 1; OutlineColor: #3d5c5c; }}\n}}\n'
    s+=lab(q[0],38,27,T,True,sec=True)
    s+=row(26,lab(f'by {q[1]}',26,16,A,True)+lab('  ·  ',26,16,M)+pic(f'Icons/{KIND[q[3]]}.png',20,6,3)+lab(q[3],26,16,M)+SP+lab({'Found':'You found this','Friend':'Your friend','Guild':'Guild mate'}[HOW[k]],26,15,HC[HOW[k]],True),10)
    s+=lab(q[4],52,16,T,wrap=True,b=12,top=True)
    s+=f'Group {{ Anchor: (Height: 98, Bottom: 14); Background: $T.@JournalInsetSurface; Padding: (Full: 11); LayoutMode: Left; {fact("StatsTravel",dist(k),"away")}{fact("members",str(q[7]),"visits this week")}{fact("season","Dec 9","placed")} }}\n'
    who=[('Tamsin','#8fb8e8'),('Mossy','#d8b66b')]
    s+=row(38,''.join(f'Group {{ Anchor: (Width: 34, Height: 34, Right: 8, Top: 2); Background: {c}; {lab(n[0],34,16,"#142528",True,"Center")} }}' for n,c in who)+gap(6)+flex('Tamsin and Mossy are there now',size=15,col=M))
    s+=SP+btn('Travel to '+q[0],True,58)+gap(h=10)+row(44,btn('Saved' if k in SAVED else 'Save',False,44,fw=True,r=10)+('' if onmap else btn('Show on map',False,44,fw=True,r=10))+btn('Report',False,44,w=104))
    return f'$T.@CodexPanel {{ Anchor: (Width: {W}); Padding: (Full: 18);\n{s}}}\n'
def filters(mapmode):
    r=row(46,f'Group {{ FlexWeight: 1; Anchor: (Height: 46, Right: 12); Background: $T.@InsetSurface; Padding: (Horizontal: 14); LayoutMode: Left; {flex("Search by name or owner",size=16,col=M)} }}\n'
        +f'Button {{ Anchor: (Width: 210, Height: 46, Right: 12); LayoutMode: Center; Style: $T.@DeskTileStyle; {lab("Sort:  ",46,15,M)}{lab("Most visited",46,15,T,True)} }}\n'
        +chip('Pictures','board',not mapmode,130,46,6)+chip('Map','worlds',mapmode,106,46,0),12)
    r+=row(42,chip('All 13','',True,84)+''.join(chip(k,i) for k,i in KIND.items())+chip('Found','path',w=104)+chip('Friends','party',w=110)+chip('Guild','guild',w=100,r=0),14)
    return r
def explore():
    ks=['market','farm','port','oasis','forge','watch','mine','grove','bay','rest','acre','spring']
    g=''.join(row(238,''.join(card(k,sel=k=='market')+(gap(12) if j<3 else '') for j,k in enumerate(ks[i:i+4])),12 if i<8 else 0) for i in(0,4,8))
    left=filters(False)+f'Group {{ FlexWeight: 1; LayoutMode: Left; Group {{ Anchor: (Width: 1296); LayoutMode: Top; {g} }} {gap(12)}Group {{ Anchor: (Width: 8, Height: 738); Background: #0b1518; Group {{ Anchor: (Left: 0, Top: 0, Width: 8, Height: 560); Background: #85c5b3; }} }} }}\n'
    return col(left)+gap(24)+detail('market')
def mapview():
    w,h=1316,752
    MAP.resize((w,h),Image.LANCZOS).save(D+'PortalMock/map.png'); Image.open(S+'/Player.png').save(D+'PortalMock/player.png')
    s=f'Group {{ Anchor: (Full: 0); Background: "PortalMock/map.png"; }}\n'
    for k,q in Q.items():
        own=q[1]=='You'; sel=k=='watch'; z=52 if sel else 42; c='#e69085' if own else HC[HOW[k]]
        x,y=int(q[5]*w/1296),int(q[6]*h/740)
        s+=place(x-z//2,y-z//2,z,z,f'Background: #101e22(0.92); OutlineSize: {3 if sel else 2}; OutlineColor: {"#f0e8d5" if sel else c}; ItemIcon {{ Anchor: (Full: 5); ItemId: "{q[2]}"; }}')
        tw=len(q[0])*8+18
        s+=place(x-tw//2,y+z//2+3,tw,22,f'Background: #101e22(0.82); Label {{ Anchor: (Full: 0); Text: "{q[0]}"; Style: (FontSize: 13, TextColor: {"#f0e8d5" if sel or k=="dock" else c}, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }}')
    def key(c,t,w): return f'Group {{ Anchor: (Width: 14, Height: 14, Right: 8, Top: 13); Background: {c}; }}\n'+lab(t,40,14,T,True,w=w)
    s+=place(14,h-54,392,40,'Background: #101e22(0.9); Padding: (Horizontal: 14); LayoutMode: Left; '+key(HC['Found'],'Found',62)+key(HC['Friend'],'Friends',72)+key(HC['Guild'],'Guild',56)+key('#e69085','Yours',56))
    s+=place(w-58,h-58,44,44,'LayoutMode: Top; '+f'$T.@SecondaryTextButton {{ Anchor: (Height: 42); Padding: (Horizontal: 0); Text: ""; Group {{ Anchor: (Width: 26, Height: 26); Background: "PortalMock/player.png"; }} }}\n')
    s+=f'Group {{ Anchor: (Full: 0); OutlineSize: 2; OutlineColor: #3d5c5c; }}\n'
    return col(filters(True)+f'Group {{ Anchor: (Width: {w}, Height: {h});\n{s}}}\n')+gap(24)+detail('watch',onmap=True)
def mine():
    w,h=449,322
    def slot(big,small,gold,lock=False): return f'Group {{ Anchor: (Width: {w}, Height: {h}); Background: $T.@JournalInsetSurface; LayoutMode: Middle; Padding: (Horizontal: 40); Group {{ Anchor: (Height: 76); LayoutMode: Center; {tile("Icons/lock.png" if lock else "Teleporter",76,0,gold,0,lock)} }}\n{gap(h=10)}{lab(big,30,18,T if gold else M,True,"Center")}{lab(small,46,14,M,al="Center",wrap=True)} }}\n'
    s=kick('Your teleporters in Wildlands','2 of 4 placed',12,28)
    s+=row(h,card('dock',w,h,action=lab('You are here',40,15,P,True,w=126)+SP+btn('Settings',False,40,w=130))+gap(14)+card('copper',w,h,action=btn('Travel',True,40,fw=True,r=8)+btn('Settings',False,40,w=130))+gap(14)
        +slot('Room for 2 more','Craft a Teleporter and place it anywhere in this world.',True)+gap(14)+slot('Want even more?','Record more memories in this world to raise your limit.',False,True),22)
    s+=kick('Saved','3 teleporters',12,28)
    s+=row(h,''.join(card(k,w,h,action=btn('Travel',True,40,fw=True,r=8)+btn('Remove',False,40,w=130))+gap(14) for k in('market','oasis','home'))
        +f'Group {{ Anchor: (Width: {w}, Height: {h}); Background: $T.@JournalInsetSurface; LayoutMode: Middle; Padding: (Horizontal: 40); Group {{ Anchor: (Height: 60); LayoutMode: Center; {pic("PortalMock/star.png",40,0,10)} }}\n{gap(h=10)}{lab("Save the ones you like",30,18,T,True,"Center")}{lab("Press the star on any teleporter to keep it here, close at hand.",46,14,M,al="Center",wrap=True)} }}\n',18)
    s+=row(76,f'Group {{ FlexWeight: 1; Background: $T.@JournalInsetSurface; Padding: (Horizontal: 18); LayoutMode: Left; {tile("Teleporter",48,16,False,14)}{flex("You also have 1 teleporter and 5 saved in Frostreach. Go to that world to use them.",size=16)} }}\n')
    return col(s)
def settings():
    def h2(t,r=''): return row(26,lab(t,26,15,P,True)+SP+(lab(r,26,14,M) if r else ''),6)
    a=lab('How it looks',34,22,T,True,b=8,sec=True)
    a+=h2('Name',f'{len("Lake Dock")} of 24')+row(46,field('Lake Dock',ph=False),14)
    a+=h2('A short note',f'{len("My boathouse and the tunnel behind it.")} of 80')+row(46,field('My boathouse and the tunnel behind it.',ph=False),14)
    a+=h2('What is it?')+row(46,''.join(chip(k,i,k=='Mines',164,46,8 if j<2 else 0) for j,(k,i) in enumerate(list(KIND.items())[:3])),8)+row(46,''.join(chip(k,i,k=='Mines',164,46,8 if j<2 else 0) for j,(k,i) in enumerate(list(KIND.items())[3:])),14)
    items=['Rail_Kart','Tool_Pickaxe_Thorium','Ore_Copper','Ingredient_Bar_Gold','Food_Bread','Rock_Gem_Diamond','Deco_Lantern','Bench_Furnace','Weapon_Sword_Iron','Wood_Fir_Trunk','Ore_Gold','Potion_Regen_Stamina','Teleporter','Bench_Alchemy','Ingredient_Bar_Silver','Ingredient_Bar_Thorium','Ore_Iron','Ore_Cobalt','Rail','Tool_Pickaxe_Iron','Deco_Bucket']
    def ic(i): return f'Button {{ Anchor: (Width: 64, Height: 64, Right: 9); Style: $T.@DeskTileStyle; {"OutlineSize: 2; OutlineColor: #d8b66b; " if i==items[0] else ""}ItemIcon {{ Anchor: (Full: 8); ItemId: "{i}"; }} }}\n'
    a+=h2('Picture','Or use the item in your hand')+row(64,''.join(map(ic,items[:7])),9)+row(64,''.join(map(ic,items[7:14])),9)+row(64,''.join(map(ic,items[14:])),0)
    a+=SP+row(50,btn('Save changes',True,50,fw=True))
    A1=f'$T.@CodexPanel {{ Anchor: (Width: 552); Padding: (Full: 22);\n{a}}}\n'
    def opt(icon,t,d,on): return f'Button {{ Anchor: (Height: 88, Bottom: 10); Style: $T.@{"SideTabSelectedStyle" if on else "DeskTileStyle"}; Padding: (Full: 14); LayoutMode: Left; {tile(f"Icons/{icon}.png",56,16,on,2,True)}{col(lab(t,28,18,P if on else T,True)+lab(d,26,14,M))}{lab("Chosen",60,15,P,True) if on else ""} }}\n'
    b=lab('Who can use it',34,22,T,True,b=8,sec=True)
    b+=opt('path','Anyone who finds it','Players step onto it once to add it. Friends and guild see it right away.',True)+opt('party','Friends and guild','Only your friends and guild members can use it.',False)+opt('lock','Only people I choose','Only you and the players below.',False)
    b+=gap(h=6)+h2('People you always allow','4 players')+row(46,field("Type a player's name",r=8)+btn('Allow',True,46,w=110),10)
    for n,c in(('Tamsin','#8fb8e8'),('Orrin','#a9d18e'),('Juniper','#e6a0b8'),('Pell','#d8b66b')): b+=f'Group {{ Anchor: (Height: 54, Bottom: 8); Background: $T.@JournalInsetSurface; Padding: (Full: 8); LayoutMode: Left; Group {{ Anchor: (Width: 38, Height: 38, Right: 12); Background: {c}; {lab(n[0],38,18,"#142528",True,"Center")} }}{flex(n,size=16,bold=True)}{btn("Remove",False,38,w=106)} }}\n'
    B1=f'$T.@CodexPanel {{ FlexWeight: 1; Padding: (Full: 22);\n{b}}}\n'
    c=kick('How others see it','',10)+row(276,SP+card('dock',408,276)+SP,18)
    c+=kick('Visitors this week','18',10)
    days=[('Mon',2),('Tue',1),('Wed',4),('Thu',2),('Fri',3),('Sat',5),('Sun',1)]
    c+=f'Group {{ Anchor: (Height: 160, Bottom: 18); Background: $T.@JournalInsetSurface; Padding: (Full: 14); LayoutMode: Left; '+''.join(f'Group {{ FlexWeight: 1; LayoutMode: Top; {gap(h=(5-v)*16+2)}{lab(str(v),20,13,T,True,"Center")}Group {{ Anchor: (Height: {v*16}, Horizontal: 10); Background: #85c5b3; }}{lab(d,22,13,M,al="Center")} }}\n' for d,v in days)+'}\n'
    c+=kick('Last visitors','',10)
    for n,t,q in(('Wren','12 minutes ago','#e6a0b8'),('Mossy','1 hour ago','#d8b66b'),('Bracken','Yesterday','#85c5b3')): c+=row(44,f'Group {{ Anchor: (Width: 34, Height: 34, Right: 12, Top: 5); Background: {q}; {lab(n[0],34,16,"#142528",True,"Center")} }}{flex(n,size=16,bold=True)}{lab(t,44,14,M)}',4)
    C1=f'$T.@CodexPanel {{ Anchor: (Width: 452); Padding: (Full: 22);\n{c}}}\n'
    return A1+gap(20)+B1+gap(20)+C1
TABS=[('Travel','worlds'),('My teleporters','StatsTravel'),('This teleporter','ledger')]
def page(sel,body):
    tabs=''.join(f'Button {{ Anchor: (Width: 224, Height: 104); LayoutMode: Center; Style: $T.@NavTab{"Active" if i==sel else ""}Style; {pic("Icons/"+ic+".png",28,10,38)}{lab(t,102,18,P if i==sel else M,True)} }}\n' for i,(t,ic) in enumerate(TABS))
    pips=''.join(f'Group {{ Anchor: (Width: 26, Height: 10, Right: 5, Top: 8); Background: {"#d8b66b" if i<2 else "#2c4548"}; }}\n' for i in range(4))
    return f'''$T = "Theme/Citadel.ui";
$T.@CodexScreen {{
$T.@CodexTopBar {{
{tile("Teleporter",68,16,True,18)}Group {{ Anchor: (Width: 500); LayoutMode: Middle; {lab("Teleporters",38,28,T,True,sec=True)}{row(24,pic("Icons/path.png",18,8,3)+lab("You are at Lake Dock in Wildlands",24,15,A,True))} }}
{tabs}{SP}Group {{ Anchor: (Width: 176); LayoutMode: Middle; {lab("Yours: 2 of 4 placed",24,15,T,True)}{row(26,pips)} }}
Group {{ Anchor: (Width: 54, Height: 104); Padding: (Top: 30, Right: 10); LayoutMode: Top; $T.@HomeButton {{ }} }}
$T.@CodexClose {{}}
}}
$T.@CodexBody {{
{body}}}
$T.@CodexFooter {{ $T.@KeyHint {{ @Key = "Esc"; @Hint = "Close"; }} }}
}}
'''
for i,(s,b) in enumerate([(0,explore()),(0,mapview()),(1,mine()),(2,settings())],1): open(D+f'PortalMock{i}.ui','w',encoding='utf8',newline='\n').write(page(s,b))
