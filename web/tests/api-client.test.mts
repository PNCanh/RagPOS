import assert from "node:assert/strict";
import { afterEach, describe, it } from "node:test";
import { ApiError, apiFetch } from "../lib/api-client.ts";

const originalFetch = globalThis.fetch;

afterEach(() => {
  globalThis.fetch = originalFetch;
});

describe("api-client rejection classification & response validation (D5-11)", () => {
  it("treats HTTP 4xx missing rejectionClass (e.g. 400/404/422 gateway/proxy) as TRANSIENT_OR_UNCERTAIN, NEVER definitive", async () => {
    globalThis.fetch = async () =>
      new Response(JSON.stringify({ message: "Bad gateway validation" }), {
        status: 422,
        headers: { "Content-Type": "application/json" },
      });

    await assert.rejects(
      () => apiFetch("/api/products", { method: "POST", idempotencyKey: "k-1", body: { name: "X" } }),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.status, 422);
        assert.equal(err.rejectionClass, "TRANSIENT_OR_UNCERTAIN");
        return true;
      },
    );
  });

  it("trusts valid rejectionClass from contract on error response", async () => {
    globalThis.fetch = async () =>
      new Response(
        JSON.stringify({
          code: "INSUFFICIENT_AVAILABLE_STOCK",
          rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
          message: "Không đủ tồn khả dụng",
        }),
        { status: 409, headers: { "Content-Type": "application/json" } },
      );

    await assert.rejects(
      () => apiFetch("/api/inventory/vouchers/stock-out", { method: "POST", idempotencyKey: "k-2", body: {} }),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.rejectionClass, "DEFINITIVE_BUSINESS_REJECTION");
        assert.equal(err.code, "INSUFFICIENT_AVAILABLE_STOCK");
        return true;
      },
    );
  });

  it("treats HTTP 202 Accepted as incomplete IN_PROGRESS, NOT completed", async () => {
    globalThis.fetch = async () =>
      new Response(JSON.stringify({ status: "ACCEPTED" }), {
        status: 202,
        headers: { "Content-Type": "application/json" },
      });

    await assert.rejects(
      () => apiFetch("/api/products", { method: "POST", idempotencyKey: "k-3", body: {} }),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.status, 202);
        assert.equal(err.rejectionClass, "IN_PROGRESS");
        return true;
      },
    );
  });

  it("rejects HTML gateway / malformed JSON 200 or empty 200 without leaking raw HTML", async () => {
    globalThis.fetch = async () =>
      new Response("<html><body><h1>502 Bad Gateway</h1></body></html>", {
        status: 200,
        headers: { "Content-Type": "text/html" },
      });

    await assert.rejects(
      () => apiFetch("/api/products"),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.rejectionClass, "TRANSIENT_OR_UNCERTAIN");
        assert.equal(err.message.includes("<html>"), false);
        return true;
      },
    );

    globalThis.fetch = async () => new Response("", { status: 200 });
    await assert.rejects(
      () => apiFetch("/api/products"),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.code, "EMPTY_RESPONSE");
        assert.equal(err.rejectionClass, "TRANSIENT_OR_UNCERTAIN");
        return true;
      },
    );
  });

  it("supports allowEmptyResponse for explicit 204 endpoints", async () => {
    globalThis.fetch = async () => new Response(null, { status: 204 });
    const res = await apiFetch<void>("/api/auth/logout", {
      method: "POST",
      allowEmptyResponse: true,
    });
    assert.equal(res, undefined);
  });

  it("keeps exact Idempotency-Key and body across 401 refresh + single retry", async () => {
    const seenRequests: { url: string; key: string | null; body: unknown }[] = [];
    let attempt = 0;

    globalThis.fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url === "/api/auth/refresh") {
        return new Response(JSON.stringify({ ok: true }), { status: 200 });
      }
      attempt++;
      const headers = new Headers(init?.headers);
      seenRequests.push({
        url,
        key: headers.get("Idempotency-Key"),
        body: init?.body,
      });
      if (attempt === 1) {
        return new Response(
          JSON.stringify({ code: "UNAUTHORIZED", rejectionClass: "AUTH_OR_PERMISSION", message: "Expired" }),
          { status: 401 },
        );
      }
      return new Response(JSON.stringify({ categoryId: "c1", categoryName: "Đồ uống" }), { status: 201 });
    };

    const result = await apiFetch<{ categoryId: string }>("/api/categories", {
      method: "POST",
      idempotencyKey: "fixed-key-123",
      body: { categoryName: "Đồ uống" },
    });

    assert.equal(result.categoryId, "c1");
    assert.equal(seenRequests.length, 2);
    assert.equal(seenRequests[0].key, "fixed-key-123");
    assert.equal(seenRequests[1].key, "fixed-key-123");
    assert.equal(seenRequests[0].body, seenRequests[1].body);
  });
});

describe("D6-05 runtime response validators & 5xx spoof protection on real API wrappers", () => {
  it("never treats HTTP 500 with spoofed DEFINITIVE_BUSINESS_REJECTION as definitive", async () => {
    globalThis.fetch = async () =>
      new Response(
        JSON.stringify({
          code: "DOWNSTREAM_ERROR",
          rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
          message: "Internal glitch",
        }),
        { status: 500, headers: { "Content-Type": "application/json" } },
      );

    await assert.rejects(
      () => apiFetch("/api/products", { method: "POST", idempotencyKey: "k-500", body: {} }),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.status, 500);
        assert.equal(err.rejectionClass, "TRANSIENT_OR_UNCERTAIN");
        return true;
      },
    );
  });

  it("rejects HTTP 200 `{}` when validateResponse fails with INVALID_RESPONSE_BODY / TRANSIENT_OR_UNCERTAIN", async () => {
    globalThis.fetch = async () =>
      new Response(JSON.stringify({}), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });

    await assert.rejects(
      () =>
        apiFetch("/api/products", {
          method: "POST",
          idempotencyKey: "k-invalid",
          body: {},
          validateResponse: (data): data is { productId: string } =>
            Boolean(data && typeof data === "object" && typeof (data as { productId?: unknown }).productId === "string"),
        }),
      (err: unknown) => {
        assert.ok(err instanceof ApiError);
        assert.equal(err.code, "INVALID_RESPONSE_BODY");
        assert.equal(err.rejectionClass, "TRANSIENT_OR_UNCERTAIN");
        return true;
      },
    );
  });
});
