"use client";
import { useEffect, useState } from "react";
import { inventoryApi } from "./api";
import { returnApi } from "@/features/returns/api";
import { REFUND_STATUS_LABELS, type ReturnRequest } from "@/types/return";
import type { ReturnReceipt } from "@/types/inventory";
import { ReturnIncidentForm, ReturnReceiveDrawer, type Context } from "./return-receive-drawer";
import { incidents, type Incident } from "./return-api";
import { progress } from "./return-helpers";

function ReceiptDetail({ctx,receipt,onCount}:{ctx:Context;receipt:ReturnReceipt;onCount?:(id:string,product:string)=>void}) {
  const [reports,setReports]=useState<Incident[]>([]);
  const [failed,setFailed]=useState(false);
  useEffect(()=>{
    let active=true;
    incidents(receipt.receiptId).then(rows=>{if(active)setReports(rows);},()=>{if(active)setFailed(true);});
    return ()=>{active=false;};
  },[receipt.receiptId]);
  return <div className="stack">
    <p>Đơn {receipt.orderId} · Yêu cầu {receipt.returnId}</p>
    {failed && <p role="alert">Không tải được sự cố.</p>}
    {receipt.items.map(i=><div key={i.receiptItemId}>
      <strong>{i.productId}</strong>
      <p>Nhận {i.receivedQuantity} · Nhập kho {i.sellableQuantity} · Hỏng {i.damagedQuantity} {i.damageReasonCode} {i.damageReasonDetail}</p>
      {reports.filter(r=>r.receiptItemId===i.receiptItemId).map(r=><div key={r.incidentId}>
        Sự cố {r.incidentId} · {r.description}
        {r.linkedCountId ? <p>Kết quả kiểm kê {r.linkedCountId}</p> :
          onCount && <button onClick={()=>onCount(r.incidentId,r.productId)}>Mở kiểm kê cho sản phẩm này</button>}
      </div>)}
      <ReturnIncidentForm ctx={ctx} id={receipt.receiptId} item={i.receiptItemId}/>
    </div>)}
  </div>;
}

export function ReturnsTab({tenantId,userId,onCount,history=false}:{tenantId:string;userId:string;onCount?:(id:string,product:string)=>void;history?:boolean}) {
  const [revision,setRevision]=useState(0);
  const [orders,setOrders]=useState<ReturnRequest[]>([]);
  const [receipts,setReceipts]=useState<ReturnReceipt[]>([]);
  const [status,setStatus]=useState("Đang tải…");
  const [query,setQuery]=useState("");
  const [open,setOpen]=useState("");
  const ctx={tenantId,userId,refresh:()=>{setOpen("");setStatus("Đang tải…");setRevision(n=>n+1);}};
  useEffect(()=>{
    let live=true;
    async function load() {
      if(history) {
        const rows=await inventoryApi.listReturnReceipts();
        if(live)setReceipts(rows);
      } else {
        const list:ReturnRequest[]=[];
        for(let page=0;live;page++) {
          const data=await returnApi.list({page,size:100});
          list.push(...data.items.filter(r=>["APPROVED","PROCESSING"].includes(r.status) && ["PENDING","PARTIAL"].includes(r.stockReturnStatus)));
          if(page+1>=data.totalPages || !data.items.length)break;
        }
        if(live)setOrders(list);
      }
      if(live)setStatus("");
    }
    load().catch(()=>{if(live)setStatus("Không tải được dữ liệu. Kiểm tra phiên và quyền truy cập.");});
    return ()=>{live=false;};
  },[history,revision,tenantId,userId]);
  const matches=(...fields:string[])=>fields.join(" ").toLowerCase().includes(query.trim().toLowerCase());
  const visible=orders.filter(r=>matches(r.returnId,r.orderId,r.orderNumber,...r.items.flatMap(i=>[i.sku,i.productName])));
  const past=receipts.filter(r=>matches(r.returnId,r.orderId,r.receiptId));
  return <section className="panel panel-body stack" style={{overflowWrap:"anywhere"}}>
    <h2>{history?"Phiếu nhận trả (gồm hàng hỏng)":"Nhận hàng trả"}</h2>
    {!history && <p>Để riêng và ghi nhãn hàng chưa duyệt hoặc chưa rõ tình trạng. Không nhập kho hay tính vào kiểm kê.</p>}
    <div className="row wrap">
      <input aria-label="Tìm phiếu trả" placeholder={history?"Mã phiếu, mã trả, đơn":"Mã trả, đơn, SKU, tên"} value={query} disabled={!!open} onChange={e=>setQuery(e.target.value)}/>
      <button disabled={!!open} onClick={ctx.refresh}>Tải lại</button>
    </div>
    {status ? <p role="status">{status}</p> : (history?past:visible).length===0 ? <p>Không tìm thấy phiếu phù hợp.</p> :
      history ? past.map(r=><article key={r.receiptId}>
        <button onClick={()=>setOpen(open===r.receiptId?"":r.receiptId)}>{r.receiptId}</button>
        <p>{r.receivedAt && new Date(r.receivedAt).toLocaleString("vi-VN")} · {r.items.every(i=>Number(i.sellableQuantity)===0)?"Không tăng tồn (hỏng 100%)":"Đã nhập kho"}</p>
        {open===r.receiptId && <ReceiptDetail ctx={ctx} receipt={r} onCount={onCount}/>}
      </article>) : visible.map(r=><article key={r.returnId}>
        <button onClick={()=>{if(!open || window.confirm("Đóng phiếu? Nội dung chưa gửi sẽ mất."))setOpen(open===r.returnId?"":r.returnId);}}>
          Đơn {r.orderNumber} · {r.returnId}
        </button>
        <p>{progress(r.items)} dòng hoàn tất · {REFUND_STATUS_LABELS[r.refundStatus]}</p>
        {open===r.returnId && <ReturnReceiveDrawer ctx={ctx} request={r}/>}
      </article>)}
  </section>;
}
