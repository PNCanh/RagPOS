import { useEffect, useState } from "react";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import { lookupInventoryOperation } from "./api";
import { classify } from "./return-helpers";
import { confirmReceipt, reportIncident } from "./return-api";
import { source, type ReceiptSource } from "./return-api";
import { canonicalHash, inflightRecoveryStore } from "@/lib/submission-guard";
import { progress } from "./return-helpers";

export type Context = {tenantId:string; userId:string; refresh:()=>void};
export const reasons = {PHYSICAL_DAMAGE:"Hư hỏng vật lý", PACKAGING_BROKEN:"Vỡ bao bì hoặc niêm phong",
  EXPIRED:"Hết hạn", QUALITY_COMPROMISED:"Không đảm bảo chất lượng", OTHER:"Khác"};

function useReturnMutation<T>(ctx:Context, operationType:string, resourceScopeId:string,
    send:(key:string,body:unknown)=>Promise<T>) {
  const op=useOperationSubmission<T>({...ctx,operationType,resourceScopeId,lookupFn:lookupInventoryOperation,
    onSuccess:ctx.refresh,onLookupSucceeded:ctx.refresh});
  const locked=(op.isLocked && !op.isPayloadMissing) || op.isBusy || op.state.status==="RESOLVED_SUCCEEDED";
  const actions=<>
    {op.isPayloadMissing && <p role="alert">Nhập lại đúng nội dung đã gửi để đối chiếu trước khi thử lại.</p>}
    {op.state.errorMessage && <p role="alert">{op.state.errorMessage}</p>}
    {op.isLocked && !op.isBusy && <button type="button" onClick={()=>void op.checkStatus()}>Tra trạng thái</button>}
    {op.state.status==="UNCERTAIN_LOCKED" && <button type="button" disabled={op.isBusy}
      onClick={()=>void op.retryUncertain(send)}>Thử lại đúng lệnh cũ</button>}
    {op.state.status==="RESOLVED_SUCCEEDED" && <p role="status">Đã ghi nhận.</p>}
  </>;
  return {op,locked,actions};
}

export function ReturnIncidentForm({ctx,id,item}:{ctx:Context;id:string;item:string}) {
  const [type,setType]=useState("WRONG_QUANTITY");
  const [description,setDescription]=useState("");
  const send=(key:string,body:unknown)=>reportIncident(id,key,body);
  const {op,locked,actions}=useReturnMutation(ctx,"REPORT_RETURN_DISCREPANCY",item,send);
  return <details><summary>Báo sai sót</summary>
    <p>Thông báo Chủ hộ, lưu sự cố chờ đồng bộ Sales. Không thay đổi số tiền hoàn.</p>
    <div className="row wrap">
      <select aria-label="Loại sai sót" disabled={locked} value={type} onChange={e=>setType(e.target.value)}>
        <option value="WRONG_QUANTITY">Sai số lượng</option><option value="WRONG_CLASSIFICATION">Sai phân loại</option>
        <option value="OTHER">Khác</option>
      </select>
      <input aria-label="Mô tả sự cố" maxLength={500} disabled={locked} value={description}
        placeholder="Mô tả sự cố" onChange={e=>setDescription(e.target.value)}/>
      <button disabled={locked || !description.trim()} onClick={()=>{
        const body={receiptItemId:item,type,description};
        if(op.isPayloadMissing){op.verifyMissingPayload(body);return;}
        void op.submit(body,"Báo sai sót "+id,key=>send(key,body));
      }}>Gửi báo cáo</button>
    </div>{actions}</details>;
}

type Draft = {actual:string; damaged:string; reason:string; detail:string};
const empty:Draft={actual:"",damaged:"",reason:"",detail:""};
export function PendingReceipts({ctx}:{ctx:Context}) {
  const [current,setCurrent]=useState("");
  const pending=inflightRecoveryStore.listActiveForUser(ctx.tenantId,ctx.userId)
    .filter(e=>e.ctx.operationType==="CONFIRM_RETURN_RECEIPT");
  return <>{pending.map(({ctx:entry})=><div key={entry.resourceScopeId}>
    <button onClick={()=>setCurrent(entry.resourceScopeId??"")}>Kiểm tra phiếu đang gửi · {entry.resourceScopeId?.slice(0,8)}</button>
    {current && current===entry.resourceScopeId && <ReturnReceiveDrawer ctx={ctx} returnId={current}/>}
  </div>)}</>;
}

export function ReturnReceiveDrawer({ctx,returnId,onDirtyChange}:{ctx:Context;returnId:string;onDirtyChange?:(dirty:boolean)=>void}) {
  return <ReceiptForm key={[ctx.tenantId,ctx.userId,returnId].join("/")} ctx={ctx} returnId={returnId} onDirtyChange={onDirtyChange}/>;
}

function ReceiptForm({ctx,returnId,onDirtyChange}:{ctx:Context;returnId:string;onDirtyChange?:(dirty:boolean)=>void}) {
  const [request,setRequest]=useState<ReceiptSource|null>(null);
  const [error,setError]=useState("");
  useEffect(()=>{
    let active=true;
    source(returnId).then(data=>{if(active)setRequest(data);},()=>{if(active)setError("Không tải được hạn mức kho. Đóng và mở lại phiếu.");});
    return ()=>{active=false;};
  },[returnId]);
  const [draft,setDraft]=useState<Record<string,Draft>>({});
  const [review,setReview]=useState(false);
  const {op,locked,actions}=useReturnMutation(ctx,"CONFIRM_RETURN_RECEIPT",returnId,confirmReceipt);
  const dirty=Object.values(draft).some(v=>Boolean(v.actual.trim() || v.damaged.trim() || v.reason || v.detail.trim())) && !locked;
  useEffect(()=>{
    onDirtyChange?.(dirty);
    return ()=>onDirtyChange?.(false);
  },[dirty,onDirtyChange]);
  useEffect(()=>{
    if(!dirty)return;
    const leave=(event:BeforeUnloadEvent)=>{event.preventDefault();event.returnValue=true;};
    const navigate=(event:MouseEvent)=>{
      if(event.target instanceof Element && event.target.closest('a[href], [role="tab"]') &&
        !window.confirm("Phiếu chưa gửi. Rời trang và bỏ nội dung đang nhập?")){
        event.preventDefault();event.stopPropagation();
      }
    };
    window.addEventListener("beforeunload",leave);
    document.addEventListener("click",navigate,true);
    return ()=>{window.removeEventListener("beforeunload",leave);document.removeEventListener("click",navigate,true);};
  },[dirty]);
  if(!request)return <>{actions}<p role="status">{error||"Đang kiểm tra hạn mức kho…"}</p></>;
  const rows=request.items.filter(x=>x.approvedQuantity>0).map(item=>{
    const value=draft[item.returnItemId]??empty;
    const remaining=item.remainingAllowed;
    const limit=op.isPayloadMissing ? item.approvedQuantity : remaining;
    const sellable=classify(value.actual,value.damaged,limit,item.quantityScale,value.reason,value.detail);
    return {item,value,remaining,sellable};
  });
  const selected=rows.filter(({value})=>value.actual || value.damaged || value.reason);
  const buildBody=(expectedOverride?:number)=>({returnId:request.returnId,lines:selected.map(({item,value})=>{
    const bad=Number(value.damaged.replace(",","."));
    return {returnItemId:item.returnItemId,expectedReceivedQuantity:expectedOverride??item.receivedQuantity,receivedQuantity:Number(value.actual.replace(",",".")),damagedQuantity:bad,
      damageReasonCode:bad?value.reason:null,damageReasonDetail:bad && value.reason==="OTHER"?value.detail:null};
  })});
  const body=buildBody();
  const canUnlockMissingNotFound=op.isPayloadMissing && op.state.lastLookupStatus==="NOT_FOUND" &&
    (!request.canReceiveStock || request.items.some(i=>i.receivedQuantity>0));
  return <div className="stack">
    <p>Hàng chưa duyệt hoặc chưa rõ tình trạng cần để riêng và ghi nhãn.</p>
    {request.syncPending && <p role="status">Kho đã ghi nhận phiếu. Đang đồng bộ với Sales.</p>}
    <strong>{progress(request.items)} dòng hoàn tất theo kho</strong>
    {rows.map(({item,value,remaining,sellable})=>{
      const update=(patch:Partial<Draft>)=>{
        op.markEdited();
        setDraft(prev=>({...prev,[item.returnItemId]:{...value,...patch}}));
      };
      const lineError=op.fieldErrors?.[item.returnItemId] ?? op.fieldErrors?.[item.productId];
      return <fieldset key={item.returnItemId} disabled={locked||review||(!op.isPayloadMissing && (!request.canReceiveStock||!remaining))} style={{minWidth:0}}>
        <legend>{item.productName}</legend>
        {lineError && <p role="alert">{lineError}</p>}
        <p>Bán được {item.sellableQuantity} · Hỏng {item.damagedQuantity}</p>
        <p>Duyệt {item.approvedQuantity} · Đã nhận {item.receivedQuantity} · Còn {remaining} {item.unitCode}</p>
        <div className="row wrap">
          <label className="field">Thực nhận<input inputMode="decimal" value={value.actual} onChange={e=>update({actual:e.target.value})}/></label>
          <label className="field">Hỏng<input inputMode="decimal" placeholder="0" value={value.damaged} onChange={e=>update({damaged:e.target.value,...(Number(e.target.value.replace(",","."))===0?{reason:"",detail:""}:{})})}/></label>
          {Number(value.damaged.replace(",","."))>0 && <select aria-label="Lý do hỏng" value={value.reason} onChange={e=>update({reason:e.target.value})}>
            <option value="">Chọn lý do hỏng</option>{Object.entries(reasons).map(([k,v])=><option value={k} key={k}>{v}</option>)}</select>}
          {value.reason==="OTHER" && <input aria-label="Chi tiết hỏng" maxLength={500} value={value.detail} onChange={e=>update({detail:e.target.value})}/>}
        </div>
        {sellable!==null ? <strong>Nhập lại kho {sellable} {item.unitCode}</strong> :
          (value.actual||value.damaged) && <p role="alert">Kiểm tra hạn mức, lý do hỏng và số lẻ (tối đa {item.quantityScale}).</p>}
      </fieldset>;
    })}
    {body.lines.some(l=>l.damagedQuantity>0) && <p>Chủ hộ sẽ nhận một cảnh báo chung cho phiếu này.</p>}
    {!request.canReceiveStock && !op.isPayloadMissing ? <p>Không còn hàng được phép nhận.</p> : !review ? <button disabled={locked||!selected.length||selected.some(x=>x.sellable===null)} onClick={()=>setReview(true)}>Xem lại phiếu</button> :
      <div className="row wrap"><button disabled={locked} onClick={()=>setReview(false)}>Sửa</button>
        <button disabled={locked} onClick={()=>{
          if(op.isPayloadMissing){
            let candidate=body;
            if(op.state.payloadHash && canonicalHash(candidate)!==op.state.payloadHash){
              const zeroCandidate=buildBody(0);
              if(canonicalHash(zeroCandidate)===op.state.payloadHash) candidate=zeroCandidate;
            }
            if(op.verifyMissingPayload(candidate)) setReview(false);
            return;
          }
          const other=inflightRecoveryStore.listActiveForUser(ctx.tenantId,ctx.userId).find(entry=>
            entry.ctx.operationType==="CONFIRM_RETURN_RECEIPT" && entry.ctx.resourceScopeId===returnId);
          if(other){setError("Đang có phiếu chờ đối chiếu. Mở lại để kiểm tra.");return;}
          void op.submit(body,"Nhận trả "+request.orderNumber,key=>confirmReceipt(key,body));
        }}>Xác nhận nhận hàng</button></div>}
    {canUnlockMissingNotFound && <button type="button" onClick={()=>{
      if(op.releaseMissingNotFound()){
        setReview(false);
        setDraft({});
        void source(returnId).then(setRequest,()=>{});
      }
    }}>Mở khóa sau khi kiểm tra NOT_FOUND</button>}
    {error && <p role="alert">{error}</p>}
    {Object.entries(op.fieldErrors??{}).filter(([key])=>key!=="remainingAllowed" && !rows.some(x=>x.item.returnItemId===key || x.item.productId===key)).map(([key,text])=><p key={key} role="alert">{String(text)}</p>)}
    {actions}
  </div>;
}
