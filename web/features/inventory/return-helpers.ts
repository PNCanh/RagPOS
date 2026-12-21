export function progress(items: {approvedQuantity: number; receivedQuantity: number}[]) {
  const approved = items.filter(i => i.approvedQuantity > 0);
  return approved.filter(i => i.receivedQuantity >= i.approvedQuantity).length + "/" + approved.length;
}

export function classify(actual: string, damaged: string, remaining: number, scale: number, reason: string, detail: string) {
  const factor = 10 ** scale;
  function units(text: string) {
    if (!/^\d+([.,]\d+)?$/.test(text) || (text.split(/[.,]/)[1]?.length ?? 0) > scale) return NaN;
    return Math.round(Number(text.replace(",", ".")) * factor);
  }
  const qty = units(actual), bad = units(damaged || "0");
  if (!Number.isSafeInteger(qty) || !Number.isSafeInteger(bad) || qty <= 0 ||
      qty > Math.round(remaining * factor) || bad > qty ||
      (bad > 0 && (!reason || (reason === "OTHER" && !detail.trim())))) return null;
  return (qty - bad) / factor;
}
