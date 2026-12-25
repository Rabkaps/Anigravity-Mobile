export interface ArtemisStatus {
  connected: boolean;
  apiLevel: number;
  canTakeScreenshot: boolean;
  foregroundPackage: string;
  lastUiChangeMs: number;
  hudVisible?: boolean;
  pausedByUser?: boolean;
}

export interface ArtemisUiNode {
  index: number;
  id?: string;
  text?: string;
  contentDesc?: string;
  className: string;
  packageName?: string;
  clickable: boolean;
  scrollable: boolean;
  editable: boolean;
  checked?: boolean;
  focused?: boolean;
  enabled: boolean;
  bounds: { left: number; top: number; right: number; bottom: number };
  center: { x: number; y: number };
}

export interface ArtemisObserveResult {
  ok: boolean;
  foregroundPackage: string;
  screenWidth: number;
  screenHeight: number;
  nodeCount: number;
  nodes: ArtemisUiNode[];
  screenshotBase64?: string;
  mimeType?: string;
  screenshotWidth?: number;
  screenshotHeight?: number;
  screenshotError?: string;
  error?: string;
}

export interface ArtemisActionResult {
  ok: boolean;
  message: string;
  method?: string;
  paused?: boolean;
  foregroundPackage?: string;
  nodeCount?: number;
  screenSummary?: string;
  error?: string;
}

export interface AnnotationSpec {
  type: "box" | "arrow" | "callout" | "pulse";
  elementIndex?: number;
  bounds?: { left: number; top: number; right: number; bottom: number };
  x?: number;
  y?: number;
  fromX?: number;
  fromY?: number;
  label?: string;
  color?: string;
  durationMs?: number;
}

export interface ArtemisHudResult {
  ok: boolean;
  visible?: boolean;
  pausedByUser?: boolean;
  caption?: string;
  error?: string;
}

/**
 * Lightweight Node 20 client for the in-process Kotlin `ArtemisBridgeServer`
 * running inside Agy Mobile on `127.0.0.1:${AGY_ARTEMIS_PORT}`.
 */
export class ArtemisClient {
  private readonly port: number;
  private readonly token: string;

  constructor(
    port: number | string | undefined = process.env.AGY_ARTEMIS_PORT,
    token: string | undefined = process.env.AGY_ARTEMIS_TOKEN
  ) {
    const parsedPort = typeof port === "number" ? port : Number.parseInt(port ?? "", 10);
    this.port = Number.isFinite(parsedPort) && parsedPort > 0 ? parsedPort : 0;
    this.token = (token ?? "").trim();
  }

  isConfigured(): boolean {
    return this.port > 0 && this.token.length > 0;
  }

  private get baseUrl(): string {
    return `http://127.0.0.1:${this.port}`;
  }

  private headers(): Record<string, string> {
    return {
      "Content-Type": "application/json",
      "X-Agy-Token": this.token,
    };
  }

  async getStatus(timeoutMs = 2000): Promise<ArtemisStatus | null> {
    if (!this.isConfigured()) return null;
    try {
      const res = await fetch(`${this.baseUrl}/status`, {
        method: "GET",
        headers: this.headers(),
        signal: AbortSignal.timeout(timeoutMs),
      });
      if (!res.ok) return null;
      return (await res.json()) as ArtemisStatus;
    } catch {
      return null;
    }
  }

  async observe(
    opts: {
      annotateSom?: boolean;
      includeScreenshot?: boolean;
      maxWidth?: number;
      quality?: number;
    } = {},
    timeoutMs = 10_000
  ): Promise<ArtemisObserveResult | null> {
    if (!this.isConfigured()) return null;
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
      const data = (await res.json()) as ArtemisObserveResult;
      return data;
    } catch {
      return null;
    }
  }

  async action(
    payload: Record<string, unknown>,
    timeoutMs = 15_000
  ): Promise<ArtemisActionResult | null> {
    if (!this.isConfigured()) return null;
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
      return (await res.json()) as ArtemisActionResult;
    } catch {
      return null;
    }
  }

  async annotate(
    annotations: AnnotationSpec[],
    clearPrevious = true,
    timeoutMs = 5000
  ): Promise<{ ok: boolean; count?: number; error?: string } | null> {
    if (!this.isConfigured()) return null;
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
      return (await res.json()) as { ok: boolean; count?: number; error?: string };
    } catch {
      return null;
    }
  }

  async clearAnnotations(timeoutMs = 5000): Promise<{ ok: boolean } | null> {
    if (!this.isConfigured()) return null;
    try {
      const res = await fetch(`${this.baseUrl}/annotate/clear`, {
        method: "POST",
        headers: this.headers(),
        body: "{}",
        signal: AbortSignal.timeout(timeoutMs),
      });
      if (!res.ok) return null;
      return (await res.json()) as { ok: boolean };
    } catch {
      return null;
    }
  }

  async updateHud(
    opts: { visible?: boolean; caption?: string; phase?: string } = {},
    timeoutMs = 5000
  ): Promise<ArtemisHudResult | null> {
    if (!this.isConfigured()) return null;
    try {
      const res = await fetch(`${this.baseUrl}/hud`, {
        method: "POST",
        headers: this.headers(),
        body: JSON.stringify(opts),
        signal: AbortSignal.timeout(timeoutMs),
      });
      if (!res.ok) return null;
      return (await res.json()) as ArtemisHudResult;
    } catch {
      return null;
    }
  }
}
