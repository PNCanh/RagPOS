import numpy as np
from contextlib import closing
from main.core import LocalStore,chunk,Line,terms
from main.settings import RagSettings
from main.service import answer
class FakeEncoder:
    def count(self,s): return len(s.split())+2
    def limit(self): return 128
    def encode(self,texts):
        out=[]
        for s in texts:
            t=terms(s); v=np.array([float('thue' in t),float('dang' in t),float('bien' in t),.01],dtype='float32'); out.append(v/np.linalg.norm(v))
        return np.asarray(out)
def test_pipeline(tmp_path,monkeypatch):
    from docx import Document
    monkeypatch.delenv('GEMINI_API_KEY',raising=False)
    folder=tmp_path/'kb';folder.mkdir(); d=Document(); d.add_paragraph('Điều 1. Thuế'); d.add_paragraph('Thuế được kê khai theo quy định.'); d.add_paragraph('Điều 2. Đăng ký'); d.save(folder/'test.docx')
    store=LocalStore(tmp_path/'index.sqlite'); enc=FakeEncoder()
    assert store.rebuild(folder,enc)==3
    a=answer('thuế',store,enc); assert a['status']=='answered'; assert a['citations'][0]['document']=='test.docx'; assert a['citations'][0]['lines'][0]['page'] is None
    assert answer('biển',store,enc)['answer']==RagSettings.NO_ANSWER.value
    with closing(store.connect()) as db: assert db.execute("SELECT count(*) FROM edges WHERE kind='CONTAINS'").fetchone()[0]>=3
    (folder/'test.docx').unlink(); assert store.rebuild(folder,enc)==0; assert answer('thuế',store,enc)['status']=='no_answer'
def test_chunk_limits():
    text='thuế '*300; ls=[Line(1,1,text,0,'page 1','1:1')]; cs=chunk(ls,FakeEncoder())
    assert len(cs)>1; assert ''.join(c['content'] for c in cs)==text; assert all(FakeEncoder().count(c['content'])<=RagSettings.MAX_CHUNK_TOKENS.value for c in cs)
def test_pdf(tmp_path):
    import pymupdf
    from main.core import parse
    p=tmp_path/'a.pdf'; d=pymupdf.open(); page=d.new_page(); page.insert_text((72,72),'First line\nSecond line'); d.save(p); d.close(); ls=parse(p); assert ls[0].page==1 and ls[1].line==2

def test_xlsx(tmp_path):
    from openpyxl import Workbook
    from main.core import parse
    p=tmp_path/'a.xlsx'; w=Workbook(); w.active.title='Data'; w.active['B3']='Example'; w.save(p); ls=parse(p); assert ls[0].line==3 and ls[0].location=='Data'


def test_cli_query_prints_only_answer(monkeypatch,capsys):
    import sys
    from main import __main__ as cli

    class FakeStore:
        def __init__(self,path):
            pass

    monkeypatch.setattr(cli,'LocalStore',FakeStore)
    monkeypatch.setattr(cli,'Encoder',lambda:object())
    monkeypatch.setattr(cli,'answer',lambda *args:{'answer':'Câu trả lời','citations':[{'document':'hidden.pdf'}]})
    monkeypatch.setattr(sys,'argv',['main','query','câu hỏi'])

    cli.main()

    assert capsys.readouterr().out=='Câu trả lời\n'

def test_gemini_rewrites_query_and_generates_answer(monkeypatch):
    import main.service as service
    monkeypatch.setenv('GEMINI_API_KEY','test-key')
    monkeypatch.delenv('GEMIN_API_KEY',raising=False)
    requests=[]

    def fake_gemini_json(api_key,model,prompt):
        requests.append(prompt)
        if '"query"' in prompt:
            return {'query':'quy định đăng ký hộ kinh doanh'}
        return {'segments':[{'text':'Cần đăng ký theo quy định.', 'ids':[1]}]}

    class FakeStore:
        def retrieve(self,query,encoder):
            assert query=='quy định đăng ký hộ kinh doanh'
            return [{
                'chunk':{
                    'document_name':'test.pdf','source':'test.pdf','sha256':'hash',
                    'lines':[{'page':1,'line':1,'location':'page 1'},{'page':1,'line':2,'location':'page 1'}],
                    'article':'1','issued_date':None,'document_number':None,
                    'content':'Hộ kinh doanh cần đăng ký.',
                },
                'score':0.8,'cosine':0.8,
            }]

    monkeypatch.setattr(service,'_gemini_json',fake_gemini_json)
    result=service.answer('Tôi phải làm gì để đăng ký?',FakeStore(),None)

    assert result['mode']=='generated_unverified'
    assert result['answer'].startswith('Cần đăng ký theo quy định.')
    assert len(requests)==2
    assert 'Tôi phải làm gì để đăng ký?' in requests[0]
    assert 'Hộ kinh doanh cần đăng ký.' in requests[1]

def test_gemini_api_key_only_and_query_fallback(monkeypatch):
    import main.service as service
    monkeypatch.setenv('GEMINI_API_KEY','test-key')
    monkeypatch.setenv('GEMIN_API_KEY','ignored-key')

    def fail_request(*args):
        raise ValueError('bad response')

    monkeypatch.setattr(service,'_gemini_json',fail_request)
    gemini=service._gemini_settings()
    assert gemini==('test-key',RagSettings.DEFAULT_GEMINI_MODEL.value)
    monkeypatch.delenv('GEMINI_API_KEY')
    assert service._gemini_settings() is None
    assert RagSettings.DEFAULT_GEMINI_MODEL.value=='gemini-3.5-flash-lite'
    assert service._query_for_retrieval('câu hỏi',gemini)=='câu hỏi'

def test_gemini_http_failure_logs_status_and_redacts_key(monkeypatch,caplog):
    import logging
    import httpx
    import main.service as service
    secret='SYNTHETIC_SECRET_VALUE'
    response=httpx.Response(
        403,
        json={'error':{'status':'PERMISSION_DENIED','message':f'API key: {secret}'}},
        request=httpx.Request('POST','https://example.test/generateContent'),
    )
    monkeypatch.setattr(service.httpx,'post',lambda *args,**kwargs:response)

    with caplog.at_level(logging.WARNING):
        query=service._query_for_retrieval('câu hỏi gốc',('test-key','gemini-2.5-flash'))

    assert query=='câu hỏi gốc'
    assert 'HTTP 403' in caplog.text
    assert 'PERMISSION_DENIED' in caplog.text
    assert secret not in caplog.text

def test_gemini_retries_temporary_unavailable(monkeypatch):
    import httpx
    import main.service as service
    from types import SimpleNamespace
    attempts=[]

    def fake_post(url,**kwargs):
        attempts.append(url)
        request=httpx.Request('POST',url)
        if len(attempts)==1:
            return httpx.Response(503,json={'error':{'status':'UNAVAILABLE'}},request=request)
        return httpx.Response(
            200,
            json={'candidates':[{'content':{'parts':[{'text':'{"query":"tax filing process"}'}]}}]},
            request=request,
        )

    monkeypatch.setattr(service.httpx,'post',fake_post)
    monkeypatch.setattr(service,'time',SimpleNamespace(sleep=lambda delay:None),raising=False)

    result=service._gemini_json('test-key','gemini-test','prompt')

    assert result=={'query':'tax filing process'}
    assert len(attempts)==2

def test_gemini_unavailable_after_retries_falls_back_to_original_query(monkeypatch):
    import httpx
    import main.service as service
    from types import SimpleNamespace
    attempts=[]

    def unavailable(url,**kwargs):
        attempts.append(url)
        return httpx.Response(
            503,
            json={'error':{'status':'UNAVAILABLE'}},
            request=httpx.Request('POST',url),
        )

    monkeypatch.setattr(service.httpx,'post',unavailable)
    monkeypatch.setattr(service,'time',SimpleNamespace(sleep=lambda delay:None),raising=False)

    question='khai thue nhu the nao'
    assert service._query_for_retrieval(question,('test-key','gemini-test'))==question
    assert len(attempts)==RagSettings.GEMINI_MAX_ATTEMPTS.value

def test_gemini_empty_segments_returns_no_answer(monkeypatch):
    import main.service as service
    monkeypatch.setenv('GEMINI_API_KEY','test-key')

    def fake_gemini_json(api_key,model,prompt):
        if '"query"' in prompt:
            return {'query':'câu hỏi'}
        return {'segments':[]}

    class FakeStore:
        def retrieve(self,query,encoder):
            return [{
                'chunk':{
                    'document_name':'test.pdf','source':'test.pdf','sha256':'hash',
                    'lines':[{'page':1,'line':1,'location':'page 1'}],
                    'article':'1','issued_date':None,'document_number':None,
                    'content':'Nguồn trả lời.',
                },
                'score':0.8,'cosine':0.8,
            }]

    monkeypatch.setattr(service,'_gemini_json',fake_gemini_json)
    result=service.answer('câu hỏi',FakeStore(),None)

    assert result=={
        'status':'no_answer',
        'mode':'none',
        'answer':RagSettings.NO_ANSWER.value,
        'citations':[],
    }

def test_gemini_query_no_hits_retries_original_question(monkeypatch):
    import main.service as service
    monkeypatch.setenv('GEMINI_API_KEY','test-key')
    monkeypatch.setattr(service,'_gemini_json',lambda *args:{'query':'truy vấn đã viết lại'})

    class FakeStore:
        def __init__(self):
            self.queries=[]

        def retrieve(self,query,encoder):
            self.queries.append(query)
            return []

    store=FakeStore()
    result=service.answer('câu hỏi gốc',store,None)

    assert store.queries==['truy vấn đã viết lại','câu hỏi gốc']
    assert result['status']=='no_answer'

def test_cli_chat_repeats_until_exit(monkeypatch,capsys,tmp_path):
    import sys
    from main import __main__ as cli

    class FakeStore:
        def __init__(self,path):
            self.path=tmp_path/'index.sqlite'
            self.path.touch()

    monkeypatch.setattr(cli,'LocalStore',FakeStore)
    monkeypatch.setattr(cli,'Encoder',lambda:object())
    monkeypatch.setattr(cli,'answer',lambda question,*args:{'answer':'Đáp án: '+question})
    questions=iter(['Câu một','Câu hai','/exit'])
    monkeypatch.setattr('builtins.input',lambda prompt:next(questions))
    monkeypatch.setattr(sys,'argv',['main','chat'])

    cli.main()

    output=capsys.readouterr().out
    assert 'RAGPOS: Đáp án: Câu một' in output
    assert 'RAGPOS: Đáp án: Câu hai' in output
    assert 'Đã kết thúc.' in output
