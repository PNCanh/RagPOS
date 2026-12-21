from pathlib import Path
from dataclasses import dataclass, asdict
import re, json, hashlib, sqlite3, unicodedata, os, tempfile
import numpy as np
from dotenv import load_dotenv
from .settings import RagSettings

ROOT = Path(__file__).resolve().parents[1]
load_dotenv(ROOT.parents[2] / '.env')  # the repository's single .env

def normalize(s):
    return ''.join(c for c in unicodedata.normalize('NFD',s.lower().replace('đ','d')) if unicodedata.category(c)!='Mn')

def terms(s):
    return set(re.findall(r'\w+',normalize(s))) - {'la','co','va','cua','cho','nhung','the','nao','gi','toi','duoc','khong','ve','hay'}

@dataclass
class Line:
    page: int | None
    line: int
    text: str
    start_at_index: int
    location: str
    block: str

def parse(path):
    lines=[]; offset=0
    def add(page,n,text,location,block):
        nonlocal offset
        if text.strip():
            lines.append(Line(page,n,text,offset,location,block)); offset+=len(text)+1
    ext=path.suffix.lower()
    if ext=='.pdf':
        import pymupdf
        with pymupdf.open(path) as doc:
            for p,page in enumerate(doc,1):
                n=0
                for b,block in enumerate(page.get_text('dict',sort=True)['blocks']):
                    for line in block.get('lines',[]):
                        n+=1; add(p,n,''.join(s['text'] for s in line['spans']),f'page {p}',f'{p}:{b}')
                if n==0: raise ValueError(f'PDF page {p} has no text; OCR required')
    elif ext=='.docx':
        from docx import Document
        from docx.table import Table
        from docx.text.paragraph import Paragraph
        d=Document(path); n=0
        for b,el in enumerate(d.element.body):
            if el.tag.endswith('}p'):
                texts=Paragraph(el,d).text.splitlines()
            elif el.tag.endswith('}tbl'):
                texts=[' | '.join(c.text.replace('\n',' ') for c in r.cells) for r in Table(el,d).rows]
            else: continue
            for t in texts:
                n+=1; add(None,n,t,'document logical lines',str(b))
    elif ext=='.xlsx':
        from openpyxl import load_workbook
        w=load_workbook(path,read_only=True,data_only=True)
        try:
            for sheet in w:
                for n,row in enumerate(sheet.iter_rows(values_only=True),1):
                    if any(c is not None for c in row):
                        add(None,n,' | '.join('' if c is None else str(c) for c in row),sheet.title,sheet.title)
        finally: w.close()
    else: raise ValueError(f'Unsupported extension: {ext}')
    if not lines: raise ValueError('No text extracted')
    return lines

def metadata(path,lines,document_type='Văn bản pháp luật'):
    if document_type != 'Văn bản pháp luật':
        return {'type':document_type,'document_name':path.name,'issued_date':None,'document_number':None,'created_at':None}
    text='\n'.join(l.text for l in lines[:40]); num=re.search(r'(?im)^\s*Số\s*[:：]\s*([^\n]+)',text)
    date=re.search(r'ngày\s+(\d{1,2})\s+tháng\s+(\d{1,2})\s+năm\s+(\d{4})',text,re.I)
    issued=None
    if date:
        from datetime import date as D
        try: issued=D(int(date[3]),int(date[2]),int(date[1])).isoformat()
        except ValueError: pass
    return {'type':'Văn bản pháp luật','document_name':path.name,'issued_date':issued,'document_number':num[1].strip() if num else None,'created_at':None}

class Encoder:
    def __init__(self):
        from sentence_transformers import SentenceTransformer
        self.model=SentenceTransformer(
            RagSettings.EMBEDDING_MODEL.value,
            device=RagSettings.DEVICE.value,
        )
        self.batch=RagSettings.EMBEDDING_BATCH_SIZE.value
    def encode(self,texts):
        return self.model.encode(texts,batch_size=self.batch,normalize_embeddings=True,convert_to_numpy=True,show_progress_bar=False).astype('float32')
    def count(self,s): return len(self.model.tokenizer.encode(s,add_special_tokens=True,truncation=False))
    def limit(self): return self.model.max_seq_length

def chunk(lines,encoder):
    patterns=[re.compile(p,re.I) for p in RagSettings.HEADING_PATTERNS.value]
    cap=min(RagSettings.MAX_CHUNK_TOKENS.value,encoder.limit()); units=[]; heading={}; buf=[]; article=None
    def flush():
        nonlocal buf
        if buf: units.append((list(buf),dict(heading),article)); buf=[]
    for line in lines:
        level=next((i for i,p in enumerate(patterns) if p.search(line.text)),None)
        if level is not None:
            flush(); heading={k:v for k,v in heading.items() if k<level}; heading[level]=line.text
            m=re.match(r'\s*Điều\s+(\d+[a-z]?)',line.text,re.I)
            if m: article=m[1]
            elif level<3: article=None
        if buf and (line.block!=buf[-1].block or line.location!=buf[-1].location): flush()
        buf.append(line)
    flush()
    # split long lines by character spans, preserving original line citation and offsets
    pieces=[]
    for ls,h,a in units:
        for l in ls:
            start=0
            while start<len(l.text):
                end=len(l.text)
                while encoder.count(l.text[start:end])>cap and end>start+1: end=start+max(1,(end-start)//2)
                if encoder.count(l.text[start:end])>cap: raise ValueError('Token cap too small')
                pieces.append((Line(l.page,l.line,l.text[start:end],l.start_at_index+start,l.location,l.block),h,a)); start=end
    if not pieces: return []
    vec=encoder.encode([p[0].text for p in pieces]); out=[]; buf=[]; previous=None; h0={}; a0=None
    def emit():
        if buf: out.append({'lines':[asdict(x) for x in buf],'content':'\n'.join(x.text for x in buf),'hierarchy':list(h0.values()),'article':a0,'start_at_index':buf[0].start_at_index})
    for i,(l,h,a) in enumerate(pieces):
        if buf and (h!=h0 or a!=a0 or l.block!=buf[-1].block or l.location!=buf[-1].location or encoder.count('\n'.join(x.text for x in buf+[l]))>cap or float(vec[i]@vec[previous])<RagSettings.SEMANTIC_BREAK_THRESHOLD.value):
            emit(); buf=[]
        if not buf: h0=h; a0=a
        buf.append(l); previous=i
    emit(); return out

SCHEMA='''CREATE TABLE chunks(id INTEGER PRIMARY KEY, data TEXT NOT NULL, vector BLOB NOT NULL);
CREATE VIRTUAL TABLE keywords USING fts5(content, tokenize='unicode61 remove_diacritics 2');
CREATE TABLE nodes(id TEXT PRIMARY KEY, kind TEXT NOT NULL, label TEXT NOT NULL);
CREATE TABLE edges(src TEXT NOT NULL, dst TEXT NOT NULL, kind TEXT NOT NULL, PRIMARY KEY(src,dst,kind));
CREATE TABLE manifest(key TEXT PRIMARY KEY,value TEXT NOT NULL);'''

class LocalStore:
    def __init__(self,path): self.path=Path(path)
    def connect(self): return sqlite3.connect(self.path)
    def rebuild(self,folder,encoder):
        self.path.parent.mkdir(parents=True,exist_ok=True); fd,name=tempfile.mkstemp(suffix='.building',dir=self.path.parent); os.close(fd); tmp=Path(name); db=sqlite3.connect(tmp)
        try:
            db.executescript(SCHEMA); count=0
            def node(id,kind,label): db.execute('INSERT OR IGNORE INTO nodes VALUES(?,?,?)',(id,kind,label))
            def edge(src,dst,kind): db.execute('INSERT OR IGNORE INTO edges VALUES(?,?,?)',(src,dst,kind))
            for p in sorted(Path(folder).rglob('*')):
                if not p.is_file() or p.suffix.lower() not in {'.pdf','.docx','.xlsx'} or p.name.startswith('~$'): continue
                source=p.relative_to(folder).as_posix(); lines=parse(p); meta=metadata(p,lines); chunks=chunk(lines,encoder); doc='doc:'+source
                node(doc,'document',source); vectors=encoder.encode([c['content'] for c in chunks]) if chunks else []; previous=None
                for c,v in zip(chunks,vectors):
                    count+=1; c.update(meta,source=source,id=count,sha256=hashlib.sha256(p.read_bytes()).hexdigest()); cid=f'chunk:{count}'
                    db.execute('INSERT INTO chunks VALUES(?,?,?)',(count,json.dumps(c,ensure_ascii=False),np.asarray(v,dtype='float32').tobytes())); db.execute('INSERT INTO keywords(rowid,content) VALUES(?,?)',(count,normalize(c['content'])))
                    node(cid,'chunk',str(count)); edge(doc,cid,'CONTAINS')
                    if previous: edge(previous,cid,'NEXT')
                    previous=cid
                    if c['article']:
                        aid=doc+':article:'+c['article']; node(aid,'article','Điều '+c['article']); edge(doc,aid,'CONTAINS'); edge(aid,cid,'CONTAINS')
                        for ref in re.findall(r'\bĐiều\s+(\d+[a-z]?)',c['content'],re.I):
                            if ref!=c['article']:
                                target=doc+':article:'+ref; node(target,'article','Điều '+ref); edge(aid,target,'POSSIBLE_REFERENCE')
            db.execute('INSERT INTO manifest VALUES(?,?)',('model',RagSettings.EMBEDDING_MODEL.value)); db.commit(); db.close(); os.replace(tmp,self.path); return count
        except BaseException:
            db.close(); tmp.unlink(missing_ok=True); raise
    def retrieve(self,q,encoder):
        if not self.path.exists(): return []
        if encoder.count(q)>encoder.limit(): raise ValueError('Question exceeds model token limit')
        from contextlib import closing
        with closing(self.connect()) as db:
            if db.execute("SELECT value FROM manifest WHERE key='model'").fetchone()[0]!=RagSettings.EMBEDDING_MODEL.value: raise ValueError('Model changed; rebuild index')
            rows=db.execute('SELECT id,data,vector FROM chunks ORDER BY id').fetchall()
            if not rows: return []
            qt=terms(q); lexical={}
            if qt:
                expr=' OR '.join('"'+t+'"' for t in sorted(qt))
                lexical={i:-score for i,score in db.execute('SELECT rowid,bm25(keywords) FROM keywords WHERE keywords MATCH ?', (expr,))}
            matrix=np.stack([np.frombuffer(r[2],dtype='float32') for r in rows]); cosine=matrix@encoder.encode([q])[0]; hits=[]
            for (i,data,_),sim in zip(rows,cosine):
                c=json.loads(data); overlap=len(qt & terms(c['content']))/max(1,len(qt)); kw=overlap if i in lexical else 0.; bm=lexical.get(i,0.)
                kw=kw*(RagSettings.KEYWORD_BASE_WEIGHT.value+RagSettings.BM25_WEIGHT.value*bm/(bm+RagSettings.BM25_EPSILON.value))
                score=RagSettings.SEMANTIC_WEIGHT.value*max(0,float(sim))+RagSettings.KEYWORD_WEIGHT.value*kw
                hits.append(dict(chunk=c,cosine=float(sim),keyword=kw,score=score,graph_bonus=0.))
            qualified=[h for h in hits if h['cosine']>=RagSettings.MIN_COSINE_SCORE.value and h['score']>=RagSettings.MIN_RETRIEVAL_SCORE.value]; qualified.sort(key=lambda h:h['score'],reverse=True)
            seeds={f"chunk:{h['chunk']['id']}" for h in qualified[:RagSettings.GRAPH_SEED_COUNT.value]}; related=set()
            for seed in seeds:
                related.update(r[0] for r in db.execute("SELECT dst FROM edges WHERE src=? AND kind='NEXT' UNION SELECT src FROM edges WHERE dst=? AND kind='NEXT'",(seed,seed)))
                related.update(r[0] for r in db.execute("SELECT e2.dst FROM edges e JOIN edges e2 ON e.src=e2.src JOIN nodes n ON n.id=e.src WHERE e.dst=? AND e.kind='CONTAINS' AND e2.kind='CONTAINS' AND n.kind='article'",(seed,)))
            for h in qualified:
                if f"chunk:{h['chunk']['id']}" in related-seeds: h['graph_bonus']=RagSettings.GRAPH_BONUS.value
            return sorted(qualified,key=lambda h:h['score']+h['graph_bonus'],reverse=True)[:RagSettings.MAX_RETRIEVED_CHUNKS.value]
