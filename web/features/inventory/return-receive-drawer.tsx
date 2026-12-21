import { useState } from "react";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import { lookupInventoryOperation } from "./api";
import { classify } from "./return-helpers";
import { confirmReceipt, reportIncident } from "./return-api";
import type { ReturnRequest } from "@/types/return";

export type Context = {tenantId:string; userId:string; refresh:()=>void};
const reasons = {PHYSICAL_DAMAGE:"Hư hỏng vật lý", PACKAGING_BROKEN:"Vỡ bao bì hoặc niêm phong",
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
export function ReturnReceiveDrawer({ctx,request}:{ctx:Context;request:ReturnRequest}) {
  const [draft,setDraft]=useState<Record<string,Draft>>({});
  const [review,setReview]=useState(false);
  const {op,locked,actions}=useReturnMutation(ctx,"CONFIRM_RETURN_RECEIPT",request.returnId,confirmReceipt);
  const rows=request.items.filter(x=>x.approvedQuantity>x.receivedQuantity).map(item=>{
    const value=draft[item.returnItemId]??empty;
    const remaining=Number((item.approvedQuantity-item.receivedQuantity).toFixed(item.quantityScale));
    const sellable=classify(value.actual,value.damaged,remaining,item.quantityScale,value.reason,value.detail);
    return {item,value,remaining,sellable};
  });
  const selected=rows.filter(({value})=>value.actual || value.damaged || value.reason);
  const body={returnId:request.returnId,lines:selected.map(({item,value})=>{
    const bad=Number(value.damaged.replace(",","."));
    return {returnItemId:item.returnItemId,receivedQuantity:Number(value.actual.replace(",",".")),damagedQuantity:bad,
      damageReasonCode:bad?value.reason:null,damageReasonDetail:bad && value.reason==="OTHER"?value.detail:null};
  })};
  return <div className="stack">
    {rows.map(({item,value,remaining,sellable})=>{
      const update=(patch:Partial<Draft>)=>{
        op.markEdited();
        setDraft(prev=>({...prev,[item.returnItemId]:{...value,...patch}}));
      };
      return <fieldset key={item.returnItemId} disabled={locked||review} style={{minWidth:0}}>
        <legend>{item.sku} · {item.productName}</legend>
        <p>Duyệt {item.approvedQuantity} · Đã nhận {item.receivedQuantity} · Còn {remaining} {item.unitCode}</p>
        <div className="row wrap">
          <label className="field">Thực nhận<input inputMode="decimal" value={value.actual} onChange={e=>update({actual:e.target.value})}/></label>
          <label className="field">Hỏng<input inputMode="decimal" placeholder="0" value={value.damaged} onChange={e=>update({damaged:e.target.value})}/></label>
          {Number(value.damaged.replace(",","."))>0 && <select aria-label="Lý do hỏng" value={value.reason} onChange={e=>update({reason:e.target.value})}>
            <option value="">Chọn lý do hỏng</option>{Object.entries(reasons).map(([k,v])=><option value={k} key={k}>{v}</option>)}</select>}
          {value.reason==="OTHER" && <input aria-label="Chi tiết hỏng" maxLength={500} value={value.detail} onChange={e=>update({detail:e.target.value})}/>}
        </div>
        {sellable!==null ? <strong>Nhập lại kho {sellable} {item.unitCode}</strong> :
          (value.actual||value.damaged) && <p role="alert">Kiểm tra hạn mức, lý do hỏng và số lẻ (tối đa {item.quantityScale}).</p>}
      </fieldset>;
    })}
    {body.lines.some(l=>l.damagedQuantity>0) && <p>Chủ hộ sẽ nhận một cảnh báo chung cho phiếu này.</p>}
    {!review ? <button disabled={locked||!selected.length||selected.some(x=>x.sellable===null)} onClick={()=>setReview(true)}>Xem lại phiếu</button> :
      <div className="row wrap"><button disabled={locked} onClick={()=>setReview(false)}>Sửa</button>
        <button disabled={locked} onClick={()=>op.isPayloadMissing ? op.verifyMissingPayload(body) : void op.submit(body,"Nhận trả "+request.orderNumber,key=>confirmReceipt(key,body))}>Xác nhận nhận hàng</button></div>}
    {actions}
  </div>;
}
