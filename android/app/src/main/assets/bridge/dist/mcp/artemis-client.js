/**
 * Lightweight Node 20 client for the in-process Kotlin `ArtemisBridgeServer`
 * running inside Agy Mobile on `127.0.0.1:${AGY_ARTEMIS_PORT}`.
 */
export class ArtemisClient {
    port;
    token;
    constructor(port = process.env.AGY_ARTEMIS_PORT, token = process.env.AGY_ARTEMIS_TOKEN) {
        const parsedPort = typeof port === "number" ? port : Number.parseInt(port ?? "", 10);
        this.port = Number.isFinite(parsedPort) && parsedPort > 0 ? parsedPort : 0;
        this.token = (token ?? "").trim();
    }
    isConfigured() {
        return this.port > 0 && this.token.length > 0;
    }
    get baseUrl() {
        return `http://127.0.0.1:${this.port}`;
    }
    headers() {
        return {
            "Content-Type": "application/json",
            "X-Agy-Token": this.token,
        };
    }
    async getStatus(timeoutMs = 2000) {
        if (!this.isConfigured())
            return null;
        try {
            const res = await fetch(`${this.baseUrl}/status`, {
                method: "GET",
                headers: this.headers(),
                signal: AbortSignal.timeout(timeoutMs),
            });
            if (!res.ok)
                return null;
            return (await res.json());
        }
        catch {
            return null;
        }
    }
    async observe(opts = {}, timeoutMs = 10_000) {
        if (!this.isConfigured())
            return null;
        try {
            const res = await fetch(`${this.baseUrl}/observe`, {
                method: "POST",
                headers: this.headers(),
                body: JSON.stringify({
                    annotateSom: opts.annotateSom ?? true,
                    includeScreenshot: opts.includeScreenshot ?? true,
                    maxWidth: opts.maxWidth ?? 720,
                    quality: opts.quality ?? 75,
                }),
                signal: AbortSignal.timeout(timeoutMs),
            });
            if (res.status === 503 || res.status === 403 || res.status === 401) {
                return null;
            }
            const data = (await res.json());
            return data;
        }
        catch {
            return null;
        }
    }
    async action(payload, timeoutMs = 15_000) {
        if (!this.isConfigured())
            return null;
        try {
            const res = await fetch(`${this.baseUrl}/action`, {
                method: "POST",
                headers: this.headers(),
                body: JSON.stringify(payload),
                signal: AbortSignal.timeout(timeoutMs),
            });
            if (res.status === 503 || res.status === 403 || res.status === 401) {
                return null;
            }
            return (await res.json());
        }
        catch {
            return null;
        }
    }
    async annotate(annotations, clearPrevious = true, timeoutMs = 5000) {
        if (!this.isConfigured())
            return null;
        try {
            const res = await fetch(`${this.baseUrl}/annotate`, {
                method: "POST",
                headers: this.headers(),
                body: JSON.stringify({ clearPrevious, annotations }),
                signal: AbortSignal.timeout(timeoutMs),
            });
            if (res.status === 503 || res.status === 403 || res.status === 401) {
                return null;
            }
            return (await res.json());
        }
        catch {
            return null;
        }
    }
    async clearAnnotations(timeoutMs = 5000) {
        if (!this.isConfigured())
            return null;
        try {
            const res = await fetch(`${this.baseUrl}/annotate/clear`, {
                method: "POST",
                headers: this.headers(),
                body: "{}",
                signal: AbortSignal.timeout(timeoutMs),
            });
            if (!res.ok)
                return null;
            return (await res.json());
        }
        catch {
            return null;
        }
    }
    async updateHud(opts = {}, timeoutMs = 5000) {
        if (!this.isConfigured())
            return null;
        try {
            const res = await fetch(`${this.baseUrl}/hud`, {
                method: "POST",
                headers: this.headers(),
                body: JSON.stringify(opts),
                signal: AbortSignal.timeout(timeoutMs),
            });
            if (!res.ok)
                return null;
            return (await res.json());
        }
        catch {
            return null;
        }
    }
}
