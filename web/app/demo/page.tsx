import { redirect } from "next/navigation";

/** The in-memory role picker was removed; demo accounts are seeded on the backend (see README). */
export default function Page() {
  redirect("/login");
}
