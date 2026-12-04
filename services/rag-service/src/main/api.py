from functools import lru_cache
from threading import Lock
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field
from .core import ROOT, LocalStore, Encoder
from .settings import RagSettings
from .service import answer
app=FastAPI(title='Local Legal RAG',version='0.1.0'); lock=Lock()
@lru_cache
def runtime():
    return LocalStore(ROOT/'data/index.sqlite'),Encoder()
class Query(BaseModel):
    question:str=Field(min_length=1,max_length=RagSettings.MAX_QUESTION_LENGTH.value)
@app.get('/health')
def health(): return {'status':'ok','index_exists':(ROOT/'data/index.sqlite').exists()}
@app.post('/v1/query')
def query(body:Query):
    if not body.question.strip(): raise HTTPException(422,'Question is blank')
    with lock:
        try: return answer(body.question,runtime()[0],runtime()[1])
        except ValueError as e: raise HTTPException(503,str(e)) from e
