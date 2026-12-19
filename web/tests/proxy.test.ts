// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { NextRequest } from "next/server";
import { proxy } from "@/proxy";

const SAMPLE_PAYMENT_ID = "11111111-1111-1111-1111-111111111111";

const GATEWAY_PATHS = [
  "/api/auth/login",
  "/api/products",
  "/api/categories/1",
  "/api/inventory/stock",
  "/api/orders?page=0&size=20",
  "/api/returns",
  "/api/law/ask",
  "/api/reports/summary",
  "/api/customers",
];

describe("web proxy gateway routing", () => {
  const originalGatewayUrl = process.env.API_GATEWAY_URL;
  const originalPaymentMockEnabled = process.env.PAYMENT_MOCK_ENABLED;

  beforeEach(() => {
    delete process.env.API_GATEWAY_URL;
    delete process.env.PAYMENT_MOCK_ENABLED;
  });

  afterEach(() => {
    if (originalGatewayUrl === undefined) {
      delete process.env.API_GATEWAY_URL;
    } else {
      process.env.API_GATEWAY_URL = originalGatewayUrl;
    }

    if (originalPaymentMockEnabled === undefined) {
      delete process.env.PAYMENT_MOCK_ENABLED;
    } else {
      process.env.PAYMENT_MOCK_ENABLED = originalPaymentMockEnabled;
    }
  });

  it("rewrites all allowed API prefixes to API_GATEWAY_URL preserving query strings", () => {
    process.env.API_GATEWAY_URL = "http://api-gateway:8080";

    for (const path of GATEWAY_PATHS) {
      const request = new NextRequest(`http://localhost:3000${path}`);
      const response = proxy(request);
      expect(response.headers.get("x-middleware-rewrite")).toBe(
        `http://api-gateway:8080${path}`
      );
      expect(response.headers.get("x-middleware-next")).toBeNull();
    }
  });

  it("falls back to http://127.0.0.1:8080 when API_GATEWAY_URL is unset or empty", () => {
    const unsetResponse = proxy(new NextRequest("http://localhost:3000/api/auth/me"));
    expect(unsetResponse.headers.get("x-middleware-rewrite")).toBe(
      "http://127.0.0.1:8080/api/auth/me"
    );

    process.env.API_GATEWAY_URL = "";
    const emptyResponse = proxy(new NextRequest("http://localhost:3000/api/orders?page=1"));
    expect(emptyResponse.headers.get("x-middleware-rewrite")).toBe(
      "http://127.0.0.1:8080/api/orders?page=1"
    );
  });

  it("gates mock payment confirm behind PAYMENT_MOCK_ENABLED === 'true' and POST", () => {
    const url = `http://localhost:3000/api/payments/${SAMPLE_PAYMENT_ID}/mock/confirm`;

    const unsetResponse = proxy(new NextRequest(url, { method: "POST" }));
    expect(unsetResponse.headers.get("x-middleware-rewrite")).toBeNull();
    expect(unsetResponse.headers.get("x-middleware-next")).toBe("1");

    process.env.PAYMENT_MOCK_ENABLED = "false";
    const disabledResponse = proxy(new NextRequest(url, { method: "POST" }));
    expect(disabledResponse.headers.get("x-middleware-rewrite")).toBeNull();
    expect(disabledResponse.headers.get("x-middleware-next")).toBe("1");

    process.env.PAYMENT_MOCK_ENABLED = "true";
    process.env.API_GATEWAY_URL = "http://api-gateway:8080";
    const enabledPostResponse = proxy(new NextRequest(url, { method: "POST" }));
    expect(enabledPostResponse.headers.get("x-middleware-rewrite")).toBe(
      `http://api-gateway:8080/api/payments/${SAMPLE_PAYMENT_ID}/mock/confirm`
    );

    const enabledGetResponse = proxy(new NextRequest(url, { method: "GET" }));
    expect(enabledGetResponse.headers.get("x-middleware-rewrite")).toBeNull();
    expect(enabledGetResponse.headers.get("x-middleware-next")).toBe("1");
  });

  it("passes through internal, non-mock payment, and page routes", () => {
    process.env.API_GATEWAY_URL = "http://api-gateway:8080";
    process.env.PAYMENT_MOCK_ENABLED = "true";

    const passThroughPaths = [
      "/internal/auth/verify-session",
      `/api/payments/${SAMPLE_PAYMENT_ID}`,
      "/login",
    ];

    for (const path of passThroughPaths) {
      const response = proxy(new NextRequest(`http://localhost:3000${path}`));
      expect(response.headers.get("x-middleware-rewrite")).toBeNull();
      expect(response.headers.get("x-middleware-next")).toBe("1");
    }
  });
});
