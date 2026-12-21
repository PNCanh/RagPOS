import React from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { ReturnsTab } from "@/features/inventory/returns-tab";

afterEach(()=>{cleanup();vi.unstubAllGlobals();localStorage.clear();sessionStorage.clear();});

it("F11 opens an all-damaged receipt and navigates to its T14 incident", async()=>{
  const count=vi.fn();
  vi.stubGlobal("fetch",vi.fn(async(url:string)=>Response.json(url.includes("/incidents")?
    [{incidentId:"inc1",receiptItemId:"row",productId:"prod",description:"Sai"}]:
    [{receiptId:"receipt1",returnId:"return1",orderId:"order1",
      items:[{receiptItemId:"row",productId:"prod",receivedQuantity:2,sellableQuantity:0,damagedQuantity:2}]}])));
  render(<ReturnsTab history tenantId="t" userId="u" onCount={count}/>);
  expect(await screen.findByText(/Không tăng tồn/)).toBeTruthy();
  fireEvent.click(screen.getByText(/receipt1/));
  fireEvent.click(await screen.findByText(/Mở kiểm kê/));
  expect(count).toHaveBeenCalledWith("inc1","prod");
});

it("successful receipt is not posted again when refresh fails",async()=>{
  let posts=0;
  vi.stubGlobal("fetch",vi.fn(async(_url:string,opts?:RequestInit)=>{
    if(opts?.method==="POST"){
      posts++;
      return Response.json({receiptId:"receipt1",returnId:"return1",status:"CONFIRMED"});
    }
    if(String(_url).includes("/source/")) return Response.json({returnId:"return1",canReceiveStock:true,items:[
      {returnItemId:"row",quantityScale:0,unitCode:"cai",approvedQuantity:3,receivedQuantity:1,remainingAllowed:2,sellableQuantity:1,damagedQuantity:0}]});
    if(posts) throw new Error("offline");
    return Response.json({totalPages:1,items:[{returnId:"return1",orderNumber:"DH01",canReceiveStock:true,status:"PROCESSING",
      stockReturnStatus:"PARTIAL",refundStatus:"PENDING",items:[{returnItemId:"row",sku:"A",productName:"A",
      quantityScale:0,unitCode:"cai",approvedQuantity:3,receivedQuantity:1}]}]});
  }));
  render(<ReturnsTab tenantId="t" userId="u"/>);
  fireEvent.click(await screen.findByText(/Đơn DH01/));
  fireEvent.change(await screen.findByLabelText("Thực nhận"),{target:{value:"2"}});
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  const button=screen.getByText("Xác nhận nhận hàng");
  fireEvent.click(button);
  fireEvent.click(button);
  await waitFor(()=>expect(screen.getByText(/Không tải được dữ liệu/)).toBeTruthy());
  fireEvent.click(screen.getByText("Tải lại"));
  expect(posts).toBe(1);
});

it("warehouse totals override stale Sales quantities even while the callback is pending",async()=>{
  const item={returnItemId:"item",sku:"A",unitCode:"chai",quantityScale:0,approvedQuantity:5,receivedQuantity:0};
  vi.stubGlobal("fetch",vi.fn(async(url:string)=>Response.json(url.includes("/source/") ?
    {returnId:"ret",canReceiveStock:true,syncPending:true,items:[{...item,receivedQuantity:3,damagedQuantity:1,sellableQuantity:2,remainingAllowed:1}]} :
    {totalPages:1,items:[{returnId:"ret",orderNumber:"OLD",status:"PROCESSING",stockReturnStatus:"PARTIAL",refundStatus:"FAILED",canReceiveStock:true,items:[item]}]})));
  render(<ReturnsTab tenantId="t" userId="u"/>);
  fireEvent.click(await screen.findByText(/Đơn OLD/));
  expect(await screen.findByText(/Đang đồng bộ với Sales/)).toBeTruthy();
  expect(screen.getByText(/Còn 1 chai/)).toBeTruthy();
  fireEvent.change(screen.getByLabelText("Thực nhận"),{target:{value:"2"}});
  expect((screen.getByText("Xem lại phiếu") as HTMLButtonElement).disabled).toBe(true);
});

it("finds older receipts by order number and keeps the warehouse history readable when Sales is offline", async()=>{
  const receipt={receiptId:"abc12345-old",returnId:"r1",orderId:"oid",orderNumber:"DH-21",
    items:[{receiptItemId:"row",productId:"prod",receivedQuantity:1,damagedQuantity:1,sellableQuantity:0,damageReasonCode:"EXPIRED"}]};
  vi.stubGlobal("fetch",vi.fn(async(url:string)=>{
    if(url.includes("/source/"))throw new Error("offline");
    if(url.includes("/incidents"))return Response.json([]);
    return Response.json(url.includes("q=DH-21")?[receipt]:[]);
  }));
  render(<ReturnsTab history tenantId="t" userId="u"/>);
  fireEvent.change(screen.getByLabelText("Tìm phiếu trả"),{target:{value:"DH-21"}});
  fireEvent.click(await screen.findByText(/Phiếu abc12345/));
  expect(screen.getAllByText(/Đơn DH-21/).length).toBeGreaterThan(0);
  expect(await screen.findByText(/Hết hạn/)).toBeTruthy();
});
