import { parseAlertSummary } from "../features/inventory/voucher-helpers.ts";
import test from "node:test";
import assert from "node:assert/strict";
import { classify, progress } from "../features/inventory/return-helpers.ts";

test("progress counts complete lines independently of units", () => {
  assert.equal(progress([{approvedQuantity:1,receivedQuantity:1},{approvedQuantity:3,receivedQuantity:0.5}]),"1/2");
});
test("accept all damaged, reject surplus, invalid scale and unexplained damage", () => {
  assert.equal(classify("2","2",2,0,"EXPIRED",""),0);
  assert.equal(classify("2.3","1",3,0,"EXPIRED",""),null);
  assert.equal(classify("2","1",1,0,"EXPIRED",""),null);
  assert.equal(classify("2","1",2,0,"OTHER"," "),null);
  assert.equal(classify("0,30","0,1",1,2,"OTHER","Méo"),0.2);
  assert.equal(classify("1","2",2,0,"EXPIRED",""),null);
});

test("T11 groups damaged quantities without including intact lines",()=>{
  const {humanText}=parseAlertSummary(JSON.stringify({receipt:{receiptId:"receipt",orderId:"order",items:[
    {returnItemId:"a",damagedQuantity:2,damageReasonCode:"EXPIRED"},{returnItemId:"b",damagedQuantity:0}
  ]},products:{a:{productName:"Trà",unitCode:"chai"},b:{productName:"Sữa"}}}));
  assert.match(humanText,/Trà 2 chai EXPIRED/);
  assert.doesNotMatch(humanText,/Sữa/);
});
