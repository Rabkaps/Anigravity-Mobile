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
    bounds: {
        left: number;
        top: number;
        right: number;
        bottom: number;
    };
    center: {
        x: number;
        y: number;
    };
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
    bounds?: {
        left: number;
        top: number;
        right: number;
        bottom: number;
    };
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
export declare class ArtemisClient {
    private readonly port;
    private readonly token;
    constructor(port?: number | string | undefined, token?: string | undefined);
    isConfigured(): boolean;
    private get baseUrl();
    private headers;
    getStatus(timeoutMs?: number): Promise<ArtemisStatus | null>;
    observe(opts?: {
        annotateSom?: boolean;
        includeScreenshot?: boolean;
        maxWidth?: number;
        quality?: number;
    }, timeoutMs?: number): Promise<ArtemisObserveResult | null>;
    action(payload: Record<string, unknown>, timeoutMs?: number): Promise<ArtemisActionResult | null>;
    annotate(annotations: AnnotationSpec[], clearPrevious?: boolean, timeoutMs?: number): Promise<{
        ok: boolean;
        count?: number;
        error?: string;
    } | null>;
    clearAnnotations(timeoutMs?: number): Promise<{
        ok: boolean;
    } | null>;
    updateHud(opts?: {
        visible?: boolean;
        caption?: string;
        phase?: string;
    }, timeoutMs?: number): Promise<ArtemisHudResult | null>;
}
