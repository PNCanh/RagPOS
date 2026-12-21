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
  fireEvent.click(screen.getByText("receipt1"));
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
    if(posts) throw new Error("offline");
    return Response.json({totalPages:1,items:[{returnId:"return1",orderNumber:"DH01",status:"PROCESSING",
      stockReturnStatus:"PARTIAL",refundStatus:"PENDING",items:[{returnItemId:"row",sku:"A",productName:"A",
      quantityScale:0,unitCode:"cai",approvedQuantity:3,receivedQuantity:1}]}]});
  }));
  render(<ReturnsTab tenantId="t" userId="u"/>);
  fireEvent.click(await screen.findByText(/Đơn DH01/));
  fireEvent.change(screen.getByLabelText("Thực nhận"),{target:{value:"2"}});
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  const button=screen.getByText("Xác nhận nhận hàng");
  fireEvent.click(button);
  fireEvent.click(button);
  await waitFor(()=>expect(screen.getByText(/Không tải được dữ liệu/)).toBeTruthy());
  fireEvent.click(screen.getByText("Tải lại"));
  expect(posts).toBe(1);
});
