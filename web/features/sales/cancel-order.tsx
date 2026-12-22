"use client";

import { useRef, useState } from "react";
import { Button, Field, Modal } from "@/components/ui";
import { pos } from "./api";

export function CancelOrder({ id, busy, run }: {
  id: string;
  busy: boolean;
  run: (action: () => Promise<void>) => void;
}) {
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState("");
  const submitting = useRef(false);
  return <>
    <Button variant="danger" disabled={busy} onClick={() => setOpen(true)}>Hủy đơn</Button>
    {open && <Modal title="Hủy đơn" onClose={() => setOpen(false)}>
      <form className="stack" onSubmit={event => {
        event.preventDefault();
        if (busy || submitting.current || !reason.trim()) return;
        setOpen(false);
        run(async () => {
          submitting.current = true;
          try { await pos.cancel(id, reason.trim()); }
          finally { submitting.current = false; }
        });
      }}>
        <Field label="Lý do hủy đơn" required value={reason} onChange={event => setReason(event.target.value)} />
        <Button variant="danger" disabled={busy || !reason.trim()}>Xác nhận hủy đơn</Button>
      </form>
    </Modal>}
  </>;
}
