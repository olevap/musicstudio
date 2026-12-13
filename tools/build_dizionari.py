import unicodedata, sys
def strip(w): return ''.join(c for c in unicodedata.normalize('NFD',w) if unicodedata.category(c)!='Mn')
def rows(fn):
    for l in open(fn,encoding='utf-8'):
        w,f=l.split(); yield w,int(f)
it=list(rows('it_50k.txt')); en=list(rows('en_50k.txt'))
itf=dict(it); enr={w:i+1 for i,(w,f) in enumerate(en)}
EXCL=set("e la li si da ne se te di do so sta sto va fa a i che qui po be unita onesta stabilita mori leggero senti capi fini scopri passera ando usci riusci falo bebe pipi mose artu toto andre jose sara papa meta menu casino ehila voila urra macche signorsi dei lo creo passero".split())
FORCE={'pero'}
best={}
for w,f in it:
    if f<300 or not w.isalpha() or w[-1] not in 'àèéìòóù': continue
    if len(w)==1: continue
    p=strip(w)
    if p==w or p in best: continue
    best[p]=(w,f)
out=[]
for p,(w,f) in best.items():
    if p in EXCL: continue
    if itf.get(p,0) > 3*f: continue
    if p not in FORCE and enr.get(p,10**9)<=20000: continue
    out.append((p,w))
out.sort()
open(sys.argv[1]+'/accenti.txt','w',encoding='utf-8').write(''.join(f'{p} {w}\n' for p,w in out))
print(len(out))
def wordlist(src,n,fn):
    seen=set(); res=[]
    for w,f in src[:n]:
        if not w.isalpha(): continue
        k=strip(w.lower())
        if not k.isascii() or k in seen: continue
        seen.add(k); res.append(k)
    open(sys.argv[1]+'/'+fn,'w').write('\n'.join(res)+'\n'); print(fn,len(res))
wordlist(it,30000,'parole_it.txt'); wordlist(en,30000,'parole_en.txt')
