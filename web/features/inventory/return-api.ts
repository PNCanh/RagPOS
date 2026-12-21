import { apiFetch } from "@/lib/api-client";
import type { ReturnReceipt } from "@/types/inventory";

const path = "/api/inventory/return-receipts";
export type Incident = {incidentId:string; receiptItemId:string; productId:string; linkedCountId:string|null; description:string};
export const incidents = (id:string) => apiFetch<Incident[]>(path+"/"+encodeURIComponent(id)+"/incidents");
export function confirmReceipt(key:string, body:unknown) {
  return apiFetch<ReturnReceipt>(path,{method:"POST",idempotencyKey:key,body,
    validateResponse: v => !!v && typeof v==="object" && "receiptId" in v && !!v.receiptId &&
      "status" in v && v.status==="CONFIRMED" && "returnId" in v && v.returnId===(body as {returnId:string}).returnId});
}
export function reportIncident(id:string,key:string,body:unknown) {
  return apiFetch<Incident>(path+"/"+encodeURIComponent(id)+"/incidents",{method:"POST",idempotencyKey:key,body,
    validateResponse: v => !!v && typeof v==="object" && "incidentId" in v && !!v.incidentId &&
      "receiptId" in v && v.receiptId===id});
}

export type ReceiptSource = {
  returnId:string; orderId:string; orderNumber:string; canReceiveStock:boolean; syncPending:boolean; refundStatus:string;
  items: {returnItemId:string; productId:string; productName:string; quantityScale:number; unitCode:string;
    approvedQuantity:number; receivedQuantity:number; remainingAllowed:number; sellableQuantity:number; damagedQuantity:number}[];
};
export const source = (id:string) => apiFetch<ReceiptSource>(path+"/source/"+encodeURIComponent(id),{
  validateResponse: v=>!!v && typeof v==="object" && "returnId" in v && v.returnId===id && "items" in v && Array.isArray(v.items)
});
export const receiptPage = (q:string,page:number) =>
  apiFetch<ReturnReceipt[]>(path+"/page?q="+encodeURIComponent(q)+"&page="+page+"&size=20");
export const receiptDetail = (id:string) => apiFetch<ReturnReceipt>(path+"/"+encodeURIComponent(id));
export const incidentLink = (id:string) => apiFetch<{receiptId:string;countId:string|null;deltaQuantity:number|null;
  adjustmentId:string|null;adjustmentStatus:string|null}>(path+"/incidents/"+encodeURIComponent(id)+"/link");
