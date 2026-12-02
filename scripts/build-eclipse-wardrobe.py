"""Build the Eclipse Court wardrobe over Hytale attachment rigs and textile value maps.
Requires the installed release Assets.zip and Pillow. Run from any directory.
"""
import io,json,os
from pathlib import Path
from zipfile import ZipFile
from PIL import Image,ImageDraw
R=Path(__file__).resolve().parents[1]/'src/main/resources'; C=R/'Common'; D=C/'Items/Cosmetics/Eternia'
Z=ZipFile(Path(os.environ['APPDATA'])/'Hytale/install/release/package/game/latest/Assets.zip')
def read(path):return Z.read('Common/Cosmetics/'+path)
def write(p,d):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(json.dumps(d,indent=2)+'\n')
def nodes(ns):
 for n in ns:
  yield n;yield from nodes(n.get('children',[]))
schemes={
 'sea':['102737','184956','297079','40979a','75b8ae','b9d9bf'],
 'midnight':['13182b','21283c','334159','495c75','7488a0','b4c1c2'],
 'indigo':['17162e','2b2447','483660','664d88','9277af','c1a1ca'],
 'linen':['54483c','847461','ac9a80','c9baa1','e1d7bb','f6ebcb'],
 'leather':['291f25','49322e','684a36','906644','bb8957','dba878'],
 'brass':['513b36','77502f','a97539','cfa455','edcd82','fff0b1']}
def color(p,t):
 vals=[bytes.fromhex(s) for s in schemes[p]];v=max(0,min(4.999,t*5));i=int(v)
 return tuple(round(a+(b-a)*(v-i)) for a,b in zip(vals[i],vals[i+1]))
items=[
 ('Eclipse_Doublet','Eclipse Doublet','overtop','Undertops/Tshirt','Undertops/Tshirt_Textures/Frilly_Shirt','sea'),
 ('Dawnfire_Diadem',"Dawnfire Diadem",'head_accessory','Head/KingsCrown','Head/KingsCrown_Red','sea'),
 ('Starweaver_Hat','Starweaver Hat','head_accessory','Head/WitchHat','Head/WitchHat_Texture','indigo'),
 ('Eclipse_Court_Trousers','Eclipse Court Trousers','pants','Pants/Pants_Straight','Pants/Pants_Straight_Textures/Wasteland_Marauder_Pants','midnight')]
for code,title,slot,mesh,texture,base in items:
 m=json.loads(read(mesh+'.blockymodel'));im=Image.open(io.BytesIO(read(texture+'.png'))).convert('RGBA')
 if code=='Dawnfire_Diadem':
  # Only Head exists on the bare player rig. Keep the crown pivot local to it
  # instead of asking the armor renderer to bind to a character-creator socket.
  mount=next(n for n in nodes(m['nodes']) if n['name']=='Hat_Ontop')
  mount['shape']['settings']['isPiece']=False
 if code=='Eclipse_Doublet':
  fitted=json.loads((D/'Prowl_Shirt.blockymodel').read_text())
  faces={n['name']:n['shape'] for n in nodes(m['nodes']) if n['shape']['type']=='box'}
  for n in nodes(fitted['nodes']):
   if n['name'] not in faces:continue
   sh=n['shape'];source=faces[n['name']]
   for k in 'xyz':sh['stretch'][k]*=sh['settings']['size'][k]/source['settings']['size'][k]
   sh['settings']=source['settings'];sh['textureLayout']=source['textureLayout']
  m=fitted
 band=set()
 if code=='Starweaver_Hat':
  crown=next(n['shape'] for n in nodes(m['nodes']) if n['name']=='Hat')
  for face in ('front','right','back','left'):
   uv=crown['textureLayout'][face];offset=uv['offset']
   assert uv['angle']==0 and not any(uv['mirror'].values())
   width=crown['settings']['size']['x' if face in ('front','back') else 'z']
   band.update((offset['x']+u,offset['y']+v) for u in range(width) for v in range(4,10))
 lum=im.convert('L');values=sorted(v for v,a in zip(lum.tobytes(),im.getchannel('A').tobytes()) if a>128);lo=values[len(values)//40];hi=values[-len(values)//40]
 for y in range(im.height):
  for x in range(im.width):
   r,g,b,a=im.getpixel((x,y))
   if not a:continue
   t=(lum.getpixel((x,y))-lo)/max(1,hi-lo);p=base
   if code=='Eclipse_Doublet':
    p='indigo' if t<.68 else 'linen';t=t*1.2 if p=='indigo' else (t-.55)*2.1
   elif code=='Eclipse_Court_Trousers':
    if b>r*1.1 or y<5:p='leather';t=min(1,t*.85+.08)
   elif code=='Dawnfire_Diadem':
    p='brass' if r-g<80 and r>b*1.15 else 'indigo' if r>g*1.4 else 'sea'
   elif (x,y) in band:p='midnight'
   im.putpixel((x,y),(*color(p,t),a))
 draw=ImageDraw.Draw(im)
 # Small embroidered details stay sharp at the game's native texel density.
 def thread(points,p='brass'):
  draw.line([(x+1,y+1) for x,y in points],fill=color(p,.06),width=2)
  draw.line(points,fill=color(p,.76),width=1);draw.point(points[0],fill=color(p,1))
 if code=='Eclipse_Doublet':
  # Mirrored lapels and graduated gold chain over shaded amethyst brocade.
  for pts in [[(1,22),(5,25),(8,29),(12,32)],[(26,22),(22,25),(19,29),(15,32)],
              [(2,27),(6,30),(10,32),(14,33),(18,32),(22,30),(25,27)]]:thread(pts)
  for x,y in [(3,27),(8,30),(14,33),(20,30),(24,27)]:
   draw.polygon([(x,y),(x+1,y+2),(x,y+4),(x-1,y+2)],fill=color('brass',.83))
  for y in [34,37,40]:draw.point((14,y),fill=color('brass',.95))
 if code=='Dawnfire_Diadem':
  # The native crown relief carries the hammered metal ridges. Preserve their shadows.
  # A faceted amethyst between chased gold studs on the front of the band.
  draw.line((2,31,15,31),fill=color('brass',.27))
  for x in (3,13):draw.point((x,29),fill=color('brass',1))
  draw.polygon([(8,27),(11,29),(8,31),(5,29)],fill=(72,35,92))
  draw.polygon([(8,27),(10,29),(7,30),(6,29)],fill=(170,103,210))
  draw.line((7,28,8,27),fill=(255,215,239))
 if code=='Starweaver_Hat':
  # Stepped five-point embroidery with raised gold on the lit edge.
  star=['....1....','....1....','...121...','111222111','.1222221.','..22222..','..22122..','.21...12.','.1.....1.']
  small=['...1...','...1...','1112111','.12221.','..222..','..2.2..','.1...1.']
  # An off-centre constellation on the exposed front panel, clear of crown folds.
  for x,y,pattern in [(88,117,star),(98,113,small),(104,119,small)]:
   for dy,row in enumerate(pattern):
    for dx,stitch in enumerate(row):
     pos=(x+dx-len(row)//2,y+dy-len(pattern)//2)
     if stitch!='.' and im.getpixel(pos)[3]:
      draw.point(pos,fill=color('brass',.96 if stitch=='1' and dy<5 else .70 if stitch=='2' else .49))
 if code=='Eclipse_Court_Trousers':
  # Braided piping down the outer thigh and a diamond clasp at the knee.
  thread([(2,13),(4,17),(2,21),(4,25),(2,29)])
  thread([(4,13),(2,17),(4,21),(2,25),(4,29)],'linen')
  draw.polygon([(6,33),(9,36),(6,39),(3,36)],fill=color('brass',.75))
  draw.polygon([(6,34),(8,36),(6,38),(4,36)],fill=color('indigo',.75))
 write(D/(code+'.blockymodel'),m);im.save(D/(code+'.png'))
 sku='Eternia_'+code;slug=code.lower()
 write(R/('Server/Item/Items/Eternia/'+sku+'.json'),dict(TranslationProperties={'Name':'eternia_services.items.'+slug},Model='Items/Cosmetics/Eternia/'+code+'.blockymodel',Texture='Items/Cosmetics/Eternia/'+code+'.png',Icon='Icons/Items/'+sku+'.png',PlayerAnimationsId='Block',Quality='Common',MaxStack=1))
 write(R/('Server/EterniaMod/Collections/'+slug+'.json'),dict(id='eternia:wearable/'+slug,name=title,kind='WEARABLE',slot=slot,assetId=sku))
 for p,line in [(R/'Server/EterniaMod/Collections/catalog.index',slug+'.json'),(R/'Server/Languages/en-US/eternia_services.lang','items.'+slug+' = '+title)]:
  if line not in p.read_text().splitlines():p.open('a',encoding='utf8').write('\n'+line+'\n')
