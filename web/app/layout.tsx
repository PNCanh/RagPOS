import type { Metadata } from "next";
import localFont from "next/font/local";
import { DemoProvider } from "@/features/demo/provider";
import "./globals.css";

const inter = localFont({
  src: "../public/fonts/Inter-Variable.ttf",
  variable: "--font-inter",
  display: "swap",
  weight: "100 900",
});

export const metadata: Metadata = {
  title: { default: "RagPOS", template: "%s | RagPOS" },
  description: "Quản lý kinh doanh trong một không gian.",
};

export default function RootLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  return (
    <html lang="vi" className={inter.variable}>
      <body>
        <DemoProvider>{children}</DemoProvider>
      </body>
    </html>
  );
}
