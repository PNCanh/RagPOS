type ServiceStatus = {
    name: string;
    url: string;
    status: string;
};

export const dynamic = "force-dynamic";

const serviceEndpoints = [
    {
        name: "API Gateway",
        url: process.env.API_GATEWAY_URL ?? "http://localhost:8080",
    },
    {
        name: "Authentication service",
        url: process.env.AUTHENTICATION_SERVICE_URL ?? "http://localhost:8081",
    },
    {
        name: "Inventory service",
        url: process.env.INVENTORY_SERVICE_URL ?? "http://localhost:8082",
    },
    {
        name: "Order service",
        url: process.env.ORDER_SERVICE_URL ?? "http://localhost:8083",
    },
    {
        name: "RAG service",
        url: process.env.RAG_SERVICE_URL ?? "http://localhost:8084",
    },
    {
        name: "Report service",
        url: process.env.REPORT_SERVICE_URL ?? "http://localhost:8085",
    },
];

async function getReadinessStatus(
    name: string,
    url: string,
): Promise<ServiceStatus> {
    try {
        const response = await fetch(`${url}/actuator/health/readiness`, {
            cache: "no-store",
        });

        if (!response.ok) {
            return { name, url, status: "DOWN" };
        }

        const body = (await response.json()) as { status?: string };
        return { name, url, status: body.status ?? "UNKNOWN" };
    } catch {
        return { name, url, status: "UNAVAILABLE" };
    }
}

function StatusBadge({ status }: { status: string }) {
    const healthy = status === "UP";

    return (
        <span className={healthy ? "text-green-600" : "text-red-600"}>
            {status}
        </span>
    );
}

async function TestStatusPage() {
    const statuses = await Promise.all(
        serviceEndpoints.map(({ name, url }) => getReadinessStatus(name, url)),
    );
    const healthyCount = statuses.filter(
        ({ status }) => status === "UP",
    ).length;

    return (
        <main className="min-h-screen bg-zinc-50 p-8 font-sans">
            <section className="mx-auto w-full max-w-3xl rounded-xl bg-white p-8 shadow-sm">
                <p className="text-sm font-medium uppercase tracking-wide text-zinc-500">
                    APP_ENV=test
                </p>
                <h1 className="mt-2 text-3xl font-semibold text-zinc-900">
                    RagPOS service status
                </h1>
                <p className="mt-2 text-zinc-600">
                    {healthyCount}/{statuses.length} services are ready.
                </p>
                <div className="mt-8 divide-y rounded-lg border">
                    {statuses.map(({ name, url, status }) => (
                        <div
                            className="flex items-center justify-between gap-4 p-4"
                            key={name}>
                            <div>
                                <p className="font-medium text-zinc-900">
                                    {name}
                                </p>
                                <p className="text-sm text-zinc-500">{url}</p>
                            </div>
                            <StatusBadge status={status} />
                        </div>
                    ))}
                </div>
            </section>
        </main>
    );
}

export default async function Home() {
    const appEnv = process.env.APP_ENV?.trim().toLowerCase();

    return appEnv === "test" ? (
        <TestStatusPage />
    ) : (
        <div>Day la App</div>
    );
}
