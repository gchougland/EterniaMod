import os,sys
D='src/main/resources/Common/UI/Custom/EterniaMod/'
def lab(t,h=22,size=15,col='$T.@Text',bold=False,extra='',anchor='',font=''):
    a=f'Height: {h}'+(', '+anchor if anchor else '')
    return f'Label {{ Anchor: ({a}); Text: "{t}"; Style: (FontSize: {size}, TextColor: {col}, VerticalAlignment: Center{", RenderBold: true" if bold else ""}{font and ", FontName: "+chr(34)+font+chr(34)}{extra}); }}\n'
def flex(t,size=15,col='$T.@Text',bold=False,extra='',font=''):
    return f'Label {{ FlexWeight: 1; Text: "{t}"; Style: (FontSize: {size}, TextColor: {col}, VerticalAlignment: Center{", RenderBold: true" if bold else ""}{font and ", FontName: "+chr(34)+font+chr(34)}{extra}); }}\n'
def kick(l,r='',b=8):
    return f'Group {{ Anchor: (Height: 22, Bottom: {b}); LayoutMode: Left; Label {{ FlexWeight: 1; Text: "{l}"; Style: $T.@CodexKickerStyle; }}'+(f' Label {{ Text: "{r}"; Style: (FontSize: 14, TextColor: $T.@Muted, VerticalAlignment: Center, HorizontalAlignment: End); }}' if r else '')+' }\n'
def img(p,w,h,**k):
    a=', '.join([f'Width: {w}',f'Height: {h}']+[f'{x}: {y}' for x,y in k.items()])
    return f'Group {{ Anchor: ({a}); Background: "{p}"; }}\n'
def btn(t,prim=False,h=44,flexw=True,b=0,r=0,w=0,dis=False,size=0):
    a=[f'Height: {h}']+([f'Bottom: {b}'] if b else [])+([f'Right: {r}'] if r else [])+([f'Width: {w}'] if w else [])
    return f'$T.@{"" if prim else "Secondary"}TextButton {{ {"FlexWeight: 1; " if flexw and not w else ""}Anchor: ({", ".join(a)}); Text: "{t}";{" Disabled: true;" if dis else ""} }}\n'
def row(h,inner,b=0,extra=''):
    return f'Group {{ Anchor: (Height: {h}{", Bottom: "+str(b) if b else ""}); LayoutMode: Left; {extra}\n{inner}}}\n'
def box(h,inner,b=12,surf='JournalInsetSurface',pad='Full: 14',lay='Top'):
    return f'Group {{ Anchor: (Height: {h}, Bottom: {b}); Background: $T.@{surf}; Padding: ({pad}); LayoutMode: {lay};\n{inner}}}\n'
def spacer(): return 'Group { FlexWeight: 1; }\n'
def rule(): return 'Group { Anchor: (Height: 1, Top: 4, Bottom: 14); Background: #85c5b3(0.25); }\n'
HOUSE='ClaimMap/SwatchHouse.png'; PROD='ClaimMap/SwatchProduction.png'

def plotrow(name,sub,pic,sel=False,home=False,h=66,muted=False):
    inner=f'Group {{ Anchor: (Width: 46, Height: 46, Top: 0, Right: 12); Background: $T.@IconTileSurface; {img(pic,40,40,Left=3,Top=3)} }}\n'
    chip='Group { Anchor: (Width: 58, Height: 20, Top: 2); Background: #d8b66b; Label { Anchor: (Full: 0); Text: "HOME"; Style: (FontSize: 12, TextColor: #142528, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); } }\n' if home else ''
    inner+=f'Group {{ FlexWeight: 1; LayoutMode: Top;\n{row(24,flex(name,16,"$T.@Primary" if sel else "$T.@Text",True)+chip)}{lab(sub,22,14,"$T.@Muted")}}}\n'
    return f'Button {{ Anchor: (Height: {h}, Bottom: 8); Padding: (Horizontal: 10, Vertical: 10); LayoutMode: Left; Style: $T.@{"SideTabSelectedStyle" if sel else "DeskTileStyle"};\n{inner}}}\n'
def hexcard(pic,n,name,active=False,guild=False):
    count=f'Label {{ Anchor: (Height: 34, Right: 10); Text: "{n}"; Style: (FontName: "Secondary", FontSize: 30, TextColor: $T.@Primary, RenderBold: true, VerticalAlignment: Center); }}\n'
    right=row(34,count+flex(name,15,'$T.@Text',True,', Wrap: true'),8)
    right+=row(38,btn('Placing' if active else 'Place',active or n>0,38,r=8)+btn('Get more',False,38))
    s=f'{img(pic,64,70,Top=5,Right=12)}Group {{ FlexWeight: 1; LayoutMode: Top;\n{right}}}\n'
    edge='OutlineSize: 2; OutlineColor: #d8b66b;' if active else ''
    return f'Group {{ Anchor: (Height: 104, Bottom: 10); Background: $T.@JournalInsetSurface; Padding: (Full: 12); LayoutMode: Left; {edge}\n{s}}}\n'
def tabs(sel):
    o=''
    for i,t in enumerate(['My plots','Guild plots']):
        on=i==sel
        o+=f'Group {{ FlexWeight: 1; Anchor: (Height: 40{", Right: 8" if i==0 else ""}); Background: $T.@{"PrimarySurface" if on else "SecondarySurface"}; Label {{ Anchor: (Full: 0); Text: "{t}"; Style: (FontSize: 15, TextColor: {"#142528" if on else "$T.@Muted"}, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }} }}\n'
    return row(40,o,16)
def left(scene):
    st=scene
    if st=='guild':
        s=tabs(1)+kick('Guild plots','1 of 2')
        s+=plotrow('Lantern Hall','4 house, 3 production',"Catalog/house/guild_hall/icon.png",True)
        s+=plotrow('New guild plot','2,500 guild Crowns','ClaimMap/SwatchFrontageFree.png')
        s+=spacer()+kick("Your guild's hexes")+hexcard(HOUSE,1,'house hex')+hexcard(PROD,2,'production hexes')
        return s
    if st=='first':
        s=tabs(0)+kick('Your plots','0 of 5')
        s+=plotrow('Your first plot','Free. Pick a spot.','ClaimMap/SwatchFrontageFree.png',True)
        s+=spacer()+kick('Your hexes')+hexcard(HOUSE,1,'house hex',True)+hexcard(PROD,1,'production hex')
        return s
    sel={'newplot':3,'packed':2,'other':1}.get(st,0)
    s=tabs(0)+kick('Your plots','3 of 5')
    s+=plotrow('Meadow Corner','2 house, 1 production','Catalog/house/the_cozy_cabin/icon.png',sel==0,True)
    s+=plotrow('Harbour Rest','1 house, 1 production','Icons/plot.png' if st=='other' else 'Catalog/house/tower_house/icon.png',sel==1)
    s+=plotrow('Old Mill','Packed. Pick to set down.','Icons/parcel.png',sel==2)
    s+=plotrow('New plot','1,500 Crowns','ClaimMap/SwatchFrontageFree.png',sel==3)
    s+=spacer()+kick('Your hexes')+hexcard(HOUSE,3,'house hexes')+hexcard(PROD,5,'production hexes',st=='placing')
    return s
def pips(name,pic,have,mx,note,ghost=0,w=26):
    p=''.join(img(pic if i<have else ('ClaimMap/SwatchFrontageFree.png' if i<have+ghost else 'ClaimMap/SwatchFree.png'),w,w*44//40,Right=5,Top=3) for i in range(mx))
    return row(34,f'Label {{ Anchor: (Width: 116); Text: "{name}"; Style: (FontSize: 15, TextColor: $T.@Text, RenderBold: true, VerticalAlignment: Center); }}\n'+p+'Group { FlexWeight: 1; }\n'+f'Label {{ Text: "{note}"; Style: (FontSize: 15, TextColor: $T.@Muted, VerticalAlignment: Center); }}\n',4)
def size(h,hm,p,pm,gh=0,gp=0,head='Size of this plot',w=26):
    return box(120,kick(head,b=6)+pips('House',HOUSE,h,hm,f'{h+gh} of {hm}',gh,w)+pips('Production',PROD,p,pm,f'{p+gp} of {pm}',gp,w))
def act(icon,name,sub,r=0):
    return f'Button {{ FlexWeight: 1; Anchor: (Height: 62{", Right: 10" if r else ""}); Style: $T.@DeskTileStyle; Padding: (Horizontal: 14, Vertical: 10); LayoutMode: Left;\n{img(icon,34,34,Top=4,Right=14)}Group {{ FlexWeight: 1; LayoutMode: Top; {lab(name,22,16,"$T.@Text",True)}{lab(sub,20,14,"$T.@Muted")} }} }}\n'
def head(kicker,title,right='',b=14):
    return kick(kicker,b=2)+row(44,flex(title,26,'$T.@Text',True,'','Secondary')+right,b)
def text(t,h=46,b=12): return f'Label {{ Anchor: (Height: {h}, Bottom: {b}); Text: "{t}"; Style: (...$T.@DefaultLabelStyle, FontSize: 16, TextColor: $T.@Muted); }}\n'
def facts(rows):
    return box(20+36*len(rows),''.join(row(36,f'Label {{ Anchor: (Width: 170); Text: "{a}"; Style: (FontSize: 15, TextColor: $T.@Muted, VerticalAlignment: Center); }}\n'+flex(b,16,c,True)) for a,b,c in rows),12,pad='Horizontal: 16, Vertical: 10')
def thing(pic,name,sub,button='',item=False,h=84,b=12):
    p=f'Group {{ Anchor: (Width: 60, Height: 60, Right: 14); Background: $T.@IconTileSurface; '+(f'ItemIcon {{ Anchor: (Full: 6); ItemId: "{pic}"; }}' if item else img(pic,54,54,Left=3,Top=3))+' }\n'
    return box(h,p+f'Group {{ FlexWeight: 1; LayoutMode: Top; {lab(name,30,17,"$T.@Text",True)}{lab(sub,24,15,"$T.@Muted")} }}\n'+(f'$T.@SecondaryTextButton {{ Anchor: (Width: 150, Height: 44, Top: 8); Text: "{button}"; }}\n' if button else ''),b,pad='Full: 12',lay='Left')
def legend(green):
    items=[('Mine','Your plots'),('MyGuild','Your guild'),('FrontageFree',green),('OtherPlayer','A neighbour'),('OtherGuild','Another guild'),('Street','Street')]
    def cell(i): return f'{img("ClaimMap/Swatch"+i[0]+".png",18,20,Top=3,Right=8)}{flex(i[1],14)}'
    return row(26,''.join(cell(i) for i in items[:3]))+row(26,''.join(cell(i) for i in items[3:]))
def right(st):
    rename='$T.@SecondaryTextButton { Anchor: (Width: 110, Height: 40); Text: "Rename"; }\n'
    if st=='overview':
        return head('Plot 1','Meadow Corner',rename)+row(62,act('Icons/worlds.png','Go there','Travel to this plot',1)+act('Icons/housing.png','This is home','/home brings you here'),10)\
          +row(62,act('Icons/move.png','Move plot','Free right now',1)+act('Icons/parcel.png','Pack plot','Free right now'),14)\
          +thing('Catalog/house/the_cozy_cabin/icon.png','The Cozy Cabin','Your house on this plot','Pack house')+size(2,4,1,6)\
          +box(70,f'{img("ClaimMap/HexSelected.png",40,44,Right=14)}Label {{ FlexWeight: 1; Text: "Press one of your hexes on the map to pick it up or swap it."; Style: (FontSize: 16, TextColor: $T.@Text, Wrap: true, VerticalAlignment: Center); }}\n',12,pad='Full: 12',lay='Left')\
          +spacer()+rule()+legend('Free spot')
    if st=='placing':
        return head('Meadow Corner','Place a production hex')+text('Green spots touch your plot. Press one, then place your hex. You can keep going until you run out.')\
          +facts([('Your production hexes','5 now, 4 after this','$T.@Text'),('Cost','Nothing. You own this hex.','$T.@Primary')])+size(2,4,1,6,0,1,'Size after placing')\
          +spacer()+btn('Place it here',True,50,False,b=10)+btn('Stop placing',False,46,False,b=6)+rule()+legend('Fits here')
    if st=='pickup':
        return head('Meadow Corner','Production hex')+text('Pick it up to use it somewhere else, on this plot or another one.',24)\
          +kick('On this hex')+thing('Catalog/prop/station_miner/icon.png','Mine Shaft','Goes back to your collection',b=8)+thing('Catalog/prop/station_farmer/icon.png','Crop Plot','Goes back to your collection')\
          +facts([('Your production hexes','5 now, 6 after this','$T.@Text'),('The ground here','Goes back to how it was','$T.@Text')])\
          +spacer()+btn('Pick up this hex',True,50,False,b=10)+btn('Swap for one of your house hexes',False,46,False,b=10)+btn('Leave it here',False,46,False,b=6)+rule()+legend('Free spot')
    if st=='newplot':
        return head('Plot 4 of 5','New plot')+text('Press a green spot beside a road to choose where it starts.',24)\
          +facts([('Cost','1,500 Crowns','$T.@Primary'),('Your Crowns','2,400 now, 900 after this','$T.@Text')])\
          +kick('Comes with')+row(84,f'{thing(HOUSE,"1 house hex","Placed on this spot",b=0)}'.replace('Anchor: (Height: 84, Bottom: 0)','FlexWeight: 1; Anchor: (Height: 84, Right: 10)',1)+thing(PROD,'1 production hex','Added to your hexes',b=0).replace('Anchor: (Height: 84, Bottom: 0)','FlexWeight: 1; Anchor: (Height: 84)',1),12)\
          +spacer()+btn('Claim for 1,500 Crowns',True,50,False,b=10)+btn('Not now',False,46,False,b=6)+rule()+legend('Free spot')
    if st=='first':
        return head('Welcome home','Pick your first plot')+text('Press a green spot beside a road. Your first plot is free, and you can move it later.',46)\
          +facts([('Cost','Free','$T.@Primary'),('Later','You can add more hexes around it','$T.@Text')])\
          +kick('What happens next')+''.join(row(40,f'Group {{ Anchor: (Width: 30, Height: 30, Top: 5, Right: 14); Background: $T.@KeycapSurface; Label {{ Anchor: (Full: 0); Text: "{i}"; Style: $T.@KeyLabelStyle; }} }}\n'+flex(t,16)) for i,t in [(1,'Claim this spot with your free house hex.'),(2,'Place your free production hex beside it.'),(3,'Choose a house and stations in your Collection.')])\
          +spacer()+btn('Claim this spot for free',True,50,False,b=10)+btn('Show me another free spot',False,46,False,b=6)+rule()+legend('Free spot')
    if st=='packed':
        return head('Packed plot','Old Mill',rename)+text('Press a green spot beside a road to set it down. The rest of the plot is shown around it.',46)\
          +facts([('Cost','Free','$T.@Primary'),('Fits here','Yes, both hexes','$T.@Text')])\
          +thing('Catalog/house/lightwood_cabin/icon.png','Lightwood Cabin','Comes back with the plot')+size(1,4,1,6)\
          +spacer()+btn('Set down Old Mill here',True,50,False,b=10)+btn('Not now',False,46,False,b=6)+rule()+legend('Free spot')
    if st=='other':
        warn=f'Group {{ Anchor: (Height: 84, Bottom: 12); Background: $T.@JournalInsetSurface; OutlineSize: 2; OutlineColor: #d8b66b; Padding: (Full: 12); LayoutMode: Left; {img("Icons/toolkit.png",44,44,Top=8,Left=8,Right=22)}Group {{ FlexWeight: 1; LayoutMode: Top; {lab("Something is out of place",30,17,"$T.@Primary",True)}{lab("2 decorations need putting back",24,15,"$T.@Muted")} }} $T.@TextButton {{ Anchor: (Width: 150, Height: 44, Top: 8); Text: "Fix my plot"; }} }}\n'
        return head('Plot 2','Harbour Rest',rename)+row(62,act('Icons/worlds.png','Go there','Travel to this plot',1)+act('Icons/housing.png','Make this home','/home will bring you here'),10)\
          +row(62,act('Icons/move.png','Move plot','Free right now',1)+act('Icons/parcel.png','Pack plot','Free right now'),14)+warn\
          +thing('Icons/housing.png','No house here yet','Pick one from your Collection','Choose a house')+size(1,4,1,6)\
          +spacer()+rule()+legend('Free spot')
    if st=='buy':
        def pick(pic,name,on): return f'Button {{ FlexWeight: 1; Anchor: (Height: 76{", Right: 10" if on else ""}); Style: $T.@{"SideTabSelectedStyle" if on else "DeskTileStyle"}; Padding: (Full: 12); LayoutMode: Left; {img(pic,46,50,Right=14)}Group {{ FlexWeight: 1; LayoutMode: Top; {lab(name,28,16,"$T.@Primary" if on else "$T.@Text",True)}{lab("500 Crowns each",22,14,"$T.@Muted")} }} }}\n'
        step=lambda a:f'Button {{ Anchor: (Width: 50, Height: 50); Style: $T.@IconButtonStyle; Label {{ Anchor: (Full: 0); Text: "{a}"; Style: (FontSize: 26, TextColor: $T.@Text, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }} }}\n'
        return head('Your hexes','Get more hexes')+text('Hexes are yours to keep. Place them on any plot, pick them up and place them again.')\
          +row(76,pick(PROD,'Production hex',True)+pick(HOUSE,'House hex',False),14)\
          +box(78,flex('How many?',17,'$T.@Text',True)+step('-')+'Label { Anchor: (Width: 76, Height: 50); Text: "2"; Style: (FontName: "Secondary", FontSize: 28, TextColor: $T.@Primary, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }\n'+step('+'),12,lay='Left')\
          +facts([('Total','1,000 Crowns','$T.@Primary'),('Your Crowns','2,400 now, 1,400 after this','$T.@Text'),('Your production hexes','5 now, 7 after this','$T.@Text')])\
          +spacer()+btn('Buy 2 for 1,000 Crowns',True,50,False,b=10)+btn('Not now',False,46,False,b=6)+rule()+legend('Free spot')
    if st=='guild':
        return head('Guild plot 1','Lantern Hall')+row(62,act('Icons/worlds.png','Go there','Travel to its edge',1)+act('Icons/path.png','Guild roads','Plan roads on this plot'),10)\
          +row(62,act('Icons/move.png','Move plot','Free right now',1)+act('Icons/parcel.png','Pack plot','Free right now'),14)\
          +thing('Catalog/house/guild_hall/icon.png','Guild Hall',"Your guild's house on this plot",'Pack house')+size(4,10,3,12,w=20)\
          +box(70,f'{img("Icons/guild.png",40,40,Right=14,Top=2)}Label {{ FlexWeight: 1; Text: "Guild hexes are shared. Your guild role decides who can place or pick them up."; Style: (FontSize: 16, TextColor: $T.@Text, Wrap: true, VerticalAlignment: Center); }}\n',12,pad='Full: 12',lay='Left')\
          +spacer()+rule()+legend('Free spot')
def chip(t,x,y,w,main=False):
    return f'Group {{ Anchor: (Left: {x-w//2}, Top: {y}, Width: {w}, Height: 26); Background: PatchStyle(TexturePath: "Theme/Surfaces/Chip.png", Border: 6); Label {{ Anchor: (Full: 0); Text: "{t}"; Style: (FontSize: 14, TextColor: {"$T.@Primary" if main else "$T.@Text"}, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }} }}\n'
def stage(st):
    pic={'buy':'overview'}.get(st,st); o=img(f'HomeMock/{pic}.png',880,770,Left=0,Top=0)
    if st!='first': o+=chip('Meadow Corner',600,448,132,st not in('guild','newplot','packed','other'))+chip('Harbour Rest',280,310,116,st=='other')
    o+=chip('Lantern Hall',560,214 if st!='guild' else 214,108,st=='guild')
    if st=='placing': o+=chip('Place here',680,646,100,True)
    if st in('newplot','first'): o+=chip('Your new plot' if st=='newplot' else 'Your first plot',*((320,176) if st=='newplot' else (520,506)),126,True)
    if st=='packed': o+=chip('Old Mill',280,176,90,True)
    pan=lambda i,a:f'@Pan {{ Anchor: ({a}, Width: 44, Height: 44); @PanIcon {{ Background: "ClaimMap/Arrow{i}.png"; }} }}\n'
    o+=pan('N','Top: 10')+pan('S','Bottom: 10')+pan('W','Left: 10')+pan('E','Right: 10')
    def tool(ic,t,x,w): return f'Button {{ Anchor: (Left: {x}, Bottom: 12, Width: {w}, Height: 40); Style: $T.@IconButtonStyle; Padding: (Horizontal: 12); LayoutMode: Left; {img(ic,20,20,Top=10,Right=8)}{flex(t,15,"$T.@Text",True)} }}\n'
    o+=tool('ClaimMap/Recentre.png','Back to me',12,140)
    if st!='first': o+=tool('Icons/housing.png','Find my plot',160,152)
    o+=f'Group {{ Anchor: (Right: 12, Top: 12, Width: 172, Height: 34); Background: PatchStyle(TexturePath: "Theme/Surfaces/Chip.png", Border: 6); Label {{ Anchor: (Full: 0); Text: "Hearthvale"; Style: (FontSize: 15, TextColor: $T.@Text, RenderBold: true, HorizontalAlignment: Center, VerticalAlignment: Center); }} }}\n'
    return o+'Group { Anchor: (Full: 0); OutlineSize: 2; OutlineColor: #d8b66b(0.55); }\n'
nav=[('Collection','collection'),('Quests','quests'),('Seasons','season'),('Guild','guild'),('Friends','members'),('Party','party'),('Home','housing'),('Crown Store','crown'),('Records','board'),('Production','storage')]
def navs():
    o=''
    for t,i in nav:
        on=t=='Home'
        o+=f'Button {{ FlexWeight: 1; Anchor: (MaxWidth: 152, Height: 64); LayoutMode: Top; Style: $T.@NavTab{"Active" if on else ""}Style; Group {{ Anchor: (Height: 38); LayoutMode: Center; {img("Icons/"+i+("" if on else "Muted")+".png",32,32,Top=4)} }} Label {{ Anchor: (Height: 24); Text: "{t}"; Style: $T.@NavLabel{"Active" if on else ""}Style; }} }}\n'
    return o
def page(st):
    wallet=f'''Group {{ Anchor: (Width: 208, Height: 64, Top: 20, Right: 12); Background: $T.@InsetSurface; Padding: (Horizontal: 18, Vertical: 12); LayoutMode: Top;
{row(20,img("Icons/coins.png",18,18,Right=6)+flex("4,250 Coins",14))}{row(20,img("Icons/crown.png",18,18,Right=6)+flex("2,400 Crowns" if st!="first" else "0 Crowns",14))}}}'''
    return f'''$T = "Theme/Citadel.ui";
@Pan = Button {{ Anchor: (Width: 44, Height: 44); Style: $T.@IconButtonStyle; }};
@PanIcon = Group {{ Anchor: (Width: 20, Height: 20); HitTestVisible: false; }};
$T.@CodexScreen {{
$T.@CodexTopBar {{
$T.@CodexEmblem {{ Group {{ Anchor: (Width: 44, Height: 44); Background: "Icons/housing.png"; }} }}
Group {{ FlexWeight: 1; LayoutMode: Middle; Label {{ Anchor: (Height: 34); Text: "Home"; Style: $T.@CodexTitleStyle; }} Label {{ Anchor: (Height: 22); Text: "Your plots and your land"; Style: $T.@CodexKickerStyle; }} }}
{wallet}
$T.@CodexClose {{}}
}}
$T.@JournalNavigation {{
{navs()}}}
$T.@CodexBody {{ Padding: (Horizontal: 32, Top: 24, Bottom: 24);
$T.@CodexPanel {{ Anchor: (Width: 336, Right: 18); Padding: (Full: 18);
{left(st if st!='buy' else 'overview')}}}
$T.@CodexPanel {{ Anchor: (Width: 912, Right: 18); Padding: (Full: 16); LayoutMode: Middle;
Group {{ Anchor: (Width: 880, Height: 770);
{stage(st)}}}
}}
$T.@CodexPanel {{ FlexWeight: 1; Padding: (Full: 24);
{right(st)}}}
}}
$T.@CodexFooter {{
$T.@KeyHint {{ @Key = "Esc"; @Hint = "Close"; }}
}}
}}
'''
for st in ['overview','placing','pickup','buy','newplot','first','guild','packed','other']:
    open(D+f'HomeMock{st.capitalize()}.ui','w',encoding='utf8',newline='\n').write(page(st))
