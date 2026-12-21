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
