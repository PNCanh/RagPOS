"use client";
import { unitLabel } from "@/features/products/validation";
import { useEffect, useState } from "react";
import { source, type ReceiptSource, incidentLink, receiptPage, receiptDetail } from "./return-api";
import { returnApi } from "@/features/returns/api";
import { REFUND_STATUS_LABELS, type ReturnRequest } from "@/types/return";
import type { ReturnReceipt } from "@/types/inventory";
import { reasons, PendingReceipts, ReturnIncidentForm, ReturnReceiveDrawer, type Context } from "./return-receive-drawer";
import { incidents, type Incident } from "./return-api";
import { progress } from "./return-helpers";

function CountResult({id}:{id:string}) {
  const [result,setResult]=useState("");
  return <div><button onClick={async()=>{
    try {
      const link=await incidentLink(id);
      setResult(link.countId ? "Phiếu đếm "+link.countId.slice(0,8)+" · Chênh lệch "+link.deltaQuantity+
        (link.adjustmentId ? " · Điều chỉnh "+link.adjustmentId.slice(0,8)+" · "+link.adjustmentStatus : " · Không điều chỉnh")
        : "Bạn không có quyền xem chi tiết kết quả này.");
    } catch {setResult("Không tải được kết quả kiểm kê.");}
  }}>Xem kết quả kiểm kê</button><p>{result}</p></div>;
}

export function OriginalReceipt({id}:{id:string}) {
  const [receipt,setReceipt]=useState<ReturnReceipt>();
  const [message,setMessage]=useState("");
  return <span><button type="button" onClick={async()=>{
    if(receipt){setReceipt(undefined);return;}
    try {
      const link=await incidentLink(id);
      const [original,reports]=await Promise.all([receiptDetail(link.receiptId),incidents(link.receiptId)]);
      setReceipt(original);
      setMessage(reports.find(r=>r.incidentId===id)?.description??"");
    } catch {setMessage("Không tải được phiếu nhận trả.");}
  }}>{receipt?"Đóng phiếu":"Xem phiếu nhận trả gốc"}</button>
  {receipt && <span> Phiếu {receipt.receiptId.slice(0,8)} · Đơn {receipt.orderId.slice(0,8)} · {message}
    {receipt.items.map(i=><span key={i.receiptItemId}> · {i.productId.slice(0,8)} nhận {i.receivedQuantity}, hỏng {i.damagedQuantity}, nhập {i.sellableQuantity}</span>)}
  </span>}{!receipt && message && <span>{message}</span>}</span>;
}

function ReceiptDetail({ctx,receipt,onCount}:{ctx:Context;receipt:ReturnReceipt;onCount?:(id:string,product:string)=>void}) {
  const [info,setInfo]=useState<ReceiptSource>();
  const [reports,setReports]=useState<Incident[]>([]);
  const [failed,setFailed]=useState(false);
  useEffect(()=>{
    let active=true;
    // Keep historical receipts accessible even when Sales is unavailable.
    source(receipt.returnId).then(data=>{if(active)setInfo(data);},()=>{});
    incidents(receipt.receiptId).then(rows=>{if(active)setReports(rows);},()=>{if(active)setFailed(true);});
    return ()=>{active=false;};
  },[receipt.receiptId,receipt.returnId]);
  return <div className="stack">
    <p>Đơn {receipt.orderNumber || info?.orderNumber || receipt.orderId} · Yêu cầu {receipt.returnId}</p>
    {info && <p>{progress(info.items)} dòng hoàn tất · Hoàn tiền {REFUND_STATUS_LABELS[info.refundStatus as ReturnRequest["refundStatus"]]}</p>}
    {info?.syncPending && <p>Kho đã ghi nhận phiếu. Đang đồng bộ với Sales.</p>}
    <p>Người nhận {receipt.receivedBy} · {receipt.status==="CONFIRMED"?"Đã xác nhận":"Chưa rõ trạng thái"}</p>
    {failed && <p role="alert">Không tải được sự cố.</p>}
    {receipt.items.map(i=><div key={i.receiptItemId}>
      <strong>{info?.items.find(line=>line.returnItemId===i.returnItemId)?.productName || i.productId}</strong>
      <p>Nhận {i.receivedQuantity} · Nhập kho {i.sellableQuantity} · Hỏng {i.damagedQuantity} {unitLabel(info?.items.find(line=>line.returnItemId===i.returnItemId)?.unitCode)}
        {i.damageReasonCode && " · "+(reasons[i.damageReasonCode as keyof typeof reasons]??"Lý do khác")} {i.damageReasonDetail}</p>
      {reports.filter(r=>r.receiptItemId===i.receiptItemId).map(r=><div key={r.incidentId}>
        Sự cố {r.incidentId} · {r.description}
        {r.linkedCountId ? <CountResult id={r.incidentId}/> :
          onCount && <button onClick={()=>onCount(r.incidentId,r.productId)}>Mở kiểm kê cho sản phẩm này</button>}
      </div>)}
      <ReturnIncidentForm ctx={ctx} id={receipt.receiptId} item={i.receiptItemId}/>
    </div>)}
  </div>;
}

export function ReturnsTab({tenantId,userId,onCount,history=false}:{tenantId:string;userId:string;onCount?:(id:string,product:string)=>void;history?:boolean}) {
  const [page,setPage]=useState(0);
  const [notice,setNotice]=useState("");
  const [revision,setRevision]=useState(0);
  const [orders,setOrders]=useState<ReturnRequest[]>([]);
  const [receipts,setReceipts]=useState<ReturnReceipt[]>([]);
  const [status,setStatus]=useState("Đang tải…");
  const [query,setQuery]=useState("");
  const historyQuery=history?query.trim():"";
  const [open,setOpen]=useState("");
  const [drawerDirty,setDrawerDirty]=useState(false);
  const ctx={tenantId,userId,refresh:()=>{setOpen("");setDrawerDirty(false);setStatus("Đang tải…");setRevision(n=>n+1);}};
  useEffect(()=>{
    let live=true;
    async function load() {
      if(history) {
        const rows=await receiptPage(historyQuery,page);
        if(live)setReceipts(rows);
      } else {
        const list:ReturnRequest[]=[];
        for(let page=0;live;page++) {
          const data=await returnApi.list({page,size:100});
          list.push(...data.items.filter(r=>r.canReceiveStock===true));
          if(page+1>=data.totalPages || !data.items.length)break;
        }
        if(live)setOrders(list);
      }
      if(live)setStatus("");
    }
    load().catch(()=>{if(live)setStatus("Không tải được dữ liệu. Kiểm tra phiên và quyền truy cập.");});
    return ()=>{live=false;};
  },[history,revision,tenantId,userId,page,historyQuery]);
  const matches=(...fields:string[])=>fields.join(" ").toLowerCase().includes(query.trim().toLowerCase());
  const visible=orders.filter(r=>matches(r.returnId,r.orderId,r.orderNumber,...r.items.flatMap(i=>[i.sku,i.productName])));
  const past=receipts;
  return <section className="panel panel-body stack" style={{overflowWrap:"anywhere"}}>
    <h2>{history?"Phiếu nhận trả (gồm hàng hỏng)":"Nhận hàng trả"}</h2>
    {!history && <p>Để riêng và ghi nhãn hàng chưa duyệt hoặc chưa rõ tình trạng. Không nhập kho hay tính vào kiểm kê.</p>}
    <div className="row wrap">
      <input aria-label="Tìm phiếu trả" placeholder={history?"Mã phiếu, mã trả, đơn":"Mã trả, đơn, SKU, tên"} value={query} disabled={!!open} onChange={e=>{setPage(0);setQuery(e.target.value);}}/>
      <button disabled={!!open} onClick={ctx.refresh}>Tải lại</button>
    </div>
    {notice && <p role="status">{notice}</p>}
    {!open && !history && <PendingReceipts ctx={ctx}/>}
    {history && <div className="row wrap">
      <button disabled={!page} onClick={()=>{setOpen("");setPage(page-1);}}>Trước</button>
      Trang {page+1}
      <button disabled={past.length<20} onClick={()=>{setOpen("");setPage(page+1);}}>Sau</button>
    </div>}
    {status ? <p role="status">{status}</p> : (history?past:visible).length===0 ? <p>Không tìm thấy phiếu phù hợp.</p> :
      history ? past.map(r=><article key={r.receiptId}>
        <button onClick={()=>setOpen(open===r.receiptId?"":r.receiptId)}>Phiếu {r.receiptId.slice(0,8)}</button>
        <p>Đơn {r.orderNumber || r.orderId.slice(0,8)} · Trả {r.returnId.slice(0,8)}</p>
        <p>{r.receivedAt && new Date(r.receivedAt).toLocaleString("vi-VN")} · {r.items.every(i=>Number(i.sellableQuantity)===0)?"Không tăng tồn (hỏng 100%)":"Đã nhập kho"}</p>
        {open===r.receiptId && <button onClick={()=>{setOpen("");setPage(0);setQuery(r.returnId);}}>Các phiếu cùng yêu cầu</button>}
        {open===r.receiptId && <ReceiptDetail ctx={ctx} receipt={r} onCount={onCount}/>}
      </article>) : visible.map(r=><article key={r.returnId}>
        <button onClick={()=>{if(!open || !drawerDirty || window.confirm("Đóng phiếu? Nội dung chưa gửi sẽ mất.")){setDrawerDirty(false);setOpen(open===r.returnId?"":r.returnId);}}}>
          Đơn {r.orderNumber} · {r.returnId}
        </button>
        <p>{progress(r.items)} dòng hoàn tất · {REFUND_STATUS_LABELS[r.refundStatus]}</p>
        {open===r.returnId && <ReturnReceiveDrawer onDirtyChange={setDrawerDirty} ctx={{...ctx,refresh:()=>{
          setNotice("Kho đã ghi nhận phiếu. Đang đồng bộ với Sales.");
          ctx.refresh();
          window.setTimeout(()=>{setNotice("");setRevision(n=>n+1);},3000);
        }}} returnId={r.returnId}/>}
      </article>)}
  </section>;
}
