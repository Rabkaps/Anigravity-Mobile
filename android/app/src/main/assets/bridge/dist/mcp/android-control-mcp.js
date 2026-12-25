#!/usr/bin/env node
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";
import { ArtemisClient } from "./artemis-client.js";
import { PrivilegeBackend } from "./privilege-backend.js";
import { parseUiTreeXml } from "./ui-tree-parser.js";
const backend = new PrivilegeBackend();
const artemis = new ArtemisClient();
function shellQuote(arg) {
    return "'" + arg.replaceAll("'", "'\\''") + "'";
}
function formatExecOutput(stdout, stderr, exitCode) {
    return [
        `exitCode: ${exitCode}`,
        stdout.trim() ? `stdout:\n${stdout.trim()}` : "",
        stderr.trim() ? `stderr:\n${stderr.trim()}` : "",
    ]
        .filter(Boolean)
        .join("\n\n");
}
async function requireElevatedOrExplain(actionName) {
    const level = await backend.detect();
    if (level === "root" || level === "shizuku") {
        return null;
    }
    return (`Action "${actionName}" requires Antigravity ARTEMIS Accessibility (rootless), ` +
        `root (su), or Shizuku (rish), but detected privilege level is "${level}" and Accessibility is disabled. ` +
        `Enable Antigravity ARTEMIS Control in Accessibility Settings, or grant su / Shizuku.`);
}
const KEYEVENT_TO_GLOBAL = {
    KEYCODE_BACK: "back",
    KEYCODE_HOME: "home",
    KEYCODE_APP_SWITCH: "recents",
};
const server = new McpServer({
    name: "android-control-mcp",
    version: "1.1.0",
});
server.tool("android_status", "Get active Android control backends (ARTEMIS Accessibility + root/shizuku/termux-api/none), foreground app, and battery state.", {}, async () => {
    const [privilegeLevel, artemisStatus] = await Promise.all([
        backend.detect(true),
        artemis.getStatus(),
    ]);
    const statusPayload = {
        accessibilityEnabled: artemisStatus?.connected ?? false,
        canTakeScreenshot: artemisStatus?.canTakeScreenshot ?? false,
        foregroundPackage: artemisStatus?.foregroundPackage || undefined,
        privilegeLevel,
    };
    if (privilegeLevel === "root" || privilegeLevel === "shizuku") {
        const [focus, battery, props] = await Promise.all([
            backend.execPrivileged("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4"),
            backend.execPrivileged("dumpsys battery | head -n 15"),
            backend.execPrivileged("getprop ro.product.model; getprop ro.build.version.release"),
        ]);
        statusPayload.device = props.stdout.trim().split("\n");
        statusPayload.focus = focus.stdout.trim();
        statusPayload.battery = battery.stdout.trim();
        return {
            content: [{ type: "text", text: JSON.stringify(statusPayload, null, 2) }],
        };
    }
    const batteryFallback = privilegeLevel === "termux-api"
        ? await backend.execPrivileged("termux-battery-status")
        : null;
    statusPayload.battery =
        batteryFallback?.stdout.trim() || "unavailable without su/shizuku/termux-api";
    return {
        content: [{ type: "text", text: JSON.stringify(statusPayload, null, 2) }],
    };
});
server.tool("android_observe", "Single-call ARTEMIS multimodal observation: returns a Set-of-Mark annotated screenshot (numbered bounding boxes [0], [1], ...) plus the indexed UI node list. Works rootless via AccessibilityService, falling back to su/Shizuku if needed.", {
    annotateSom: z.boolean().default(true),
    includeScreenshot: z.boolean().default(true),
    maxWidth: z.number().int().min(320).max(1440).default(720),
}, async ({ annotateSom, includeScreenshot, maxWidth }) => {
    const obs = await artemis.observe({ annotateSom, includeScreenshot, maxWidth });
    if (obs?.ok) {
        const content = [];
        if (obs.screenshotBase64 && obs.mimeType) {
            content.push({
                type: "image",
                data: obs.screenshotBase64,
                mimeType: obs.mimeType,
            });
        }
        else if (includeScreenshot) {
            const level = await backend.detect();
            if (level === "root" || level === "shizuku") {
                const shot = await backend.execPrivilegedBinary("screencap -p");
                if (shot.exitCode === 0 && shot.stdout.length > 0) {
                    content.push({
                        type: "image",
                        data: shot.stdout.toString("base64"),
                        mimeType: "image/png",
                    });
                }
            }
        }
        const meta = {
            backend: "artemis_accessibility",
            foregroundPackage: obs.foregroundPackage,
            screenWidth: obs.screenWidth,
            screenHeight: obs.screenHeight,
            nodeCount: obs.nodeCount,
            ...(obs.screenshotError && !obs.screenshotBase64
                ? { screenshotNote: obs.screenshotError }
                : {}),
            nodes: obs.nodes,
        };
        content.push({ type: "text", text: JSON.stringify(meta, null, 2) });
        return { content };
    }
    // Fallback to PrivilegeBackend (screencap + uiautomator dump)
    const blocked = await requireElevatedOrExplain("android_observe");
    if (blocked) {
        return { content: [{ type: "text", text: blocked }], isError: true };
    }
    const dumpPath = `/data/local/tmp/agy_ui_dump_${process.pid}_${Date.now()}.xml`;
    const [shot, tree] = await Promise.all([
        includeScreenshot ? backend.execPrivilegedBinary("screencap -p") : Promise.resolve(null),
        backend.execPrivileged(`uiautomator dump ${dumpPath} >/dev/null 2>&1 && cat ${dumpPath}; rm -f ${dumpPath}`),
    ]);
    const content = [];
    if (shot && shot.exitCode === 0 && shot.stdout.length > 0) {
        content.push({
            type: "image",
            data: shot.stdout.toString("base64"),
            mimeType: "image/png",
        });
    }
    const nodes = tree.stdout.includes("<hierarchy") ? parseUiTreeXml(tree.stdout) : [];
    content.push({
        type: "text",
        text: JSON.stringify({
            backend: "privilege_fallback",
            nodeCount: nodes.length,
            nodes,
        }, null, 2),
    });
    return { content };
});
server.tool("android_tap_element", "Semantically tap a UI element by its index from the latest android_observe / android_ui_tree snapshot (tries ACTION_CLICK, falls back to gesture tap).", {
    index: z.number().int().nonnegative(),
    waitSettleMs: z.number().int().min(0).max(5000).default(600),
}, async ({ index, waitSettleMs }) => {
    const res = await artemis.action({ action: "tap_element", index, waitSettleMs });
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_tap_element requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_tap_text", "Semantically find and tap a visible element by its text or contentDescription.", {
    text: z.string().min(1),
    exact: z.boolean().default(false),
    waitSettleMs: z.number().int().min(0).max(5000).default(600),
}, async ({ text, exact, waitSettleMs }) => {
    const res = await artemis.action({ action: "tap_text", text, exact, waitSettleMs });
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_tap_text requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_tap_id", "Semantically find and tap a visible element by its Android view resource-id (full or short suffix).", {
    resourceId: z.string().min(1),
    waitSettleMs: z.number().int().min(0).max(5000).default(600),
}, async ({ resourceId, waitSettleMs }) => {
    const res = await artemis.action({ action: "tap_id", resourceId, waitSettleMs });
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_tap_id requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_scroll", "Scroll the screen in a direction (up, down, left, right) using native accessibility scroll or smooth gesture.", {
    direction: z.enum(["up", "down", "left", "right"]),
    waitSettleMs: z.number().int().min(0).max(5000).default(600),
}, async ({ direction, waitSettleMs }) => {
    const res = await artemis.action({ action: "scroll", direction, waitSettleMs });
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_scroll requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_scroll_to_text", "Fast compound search: scrolls a list locally on-device (~380ms/step, single tool call!) until text or contentDescription appears, or until reaching the end of the list. Optionally taps the match immediately.", {
    text: z.string().min(1),
    direction: z.enum(["down", "up", "left", "right"]).default("down"),
    maxScrolls: z.number().int().min(1).max(30).default(12),
    tapWhenFound: z.boolean().default(false),
    exact: z.boolean().default(false),
}, async ({ text, direction, maxScrolls, tapWhenFound, exact }) => {
    const res = await artemis.action({ action: "scroll_to_text", text, direction, maxScrolls, tapWhenFound, exact }, 30_000);
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_scroll_to_text requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_open_app", "Launch any installed Android app by human name (e.g. 'Contacts', 'WhatsApp', 'Settings', 'YouTube') or exact package name. Returns the newly opened screen's compact UI tree immediately.", {
    query: z.string().min(1),
}, async ({ query }) => {
    const res = await artemis.action({ action: "open_app", query });
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_open_app requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_annotate", "Draw non-blocking visual overlays on the Android screen (highlight boxes, curved arrows, concentric pulse rings, and callout tooltips) to guide the user or explain UI elements. Automatically hidden during screenshots.", {
    annotations: z
        .array(z.object({
        type: z.enum(["box", "arrow", "callout", "pulse"]),
        elementIndex: z.number().int().nonnegative().optional(),
        bounds: z
            .object({
            left: z.number().int(),
            top: z.number().int(),
            right: z.number().int(),
            bottom: z.number().int(),
        })
            .optional(),
        x: z.number().optional(),
        y: z.number().optional(),
        fromX: z.number().optional(),
        fromY: z.number().optional(),
        label: z.string().optional(),
        color: z.string().optional(),
        durationMs: z.number().int().min(0).max(60_000).default(6000),
    }))
        .min(1)
        .max(24),
    clearPrevious: z.boolean().default(true),
}, async ({ annotations, clearPrevious }) => {
    const res = await artemis.annotate(annotations, clearPrevious);
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_annotate requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_clear_annotations", "Clear all active on-screen visual annotations (boxes, arrows, callouts, pulses).", {}, async () => {
    const res = await artemis.clearAnnotations();
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_clear_annotations requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_hud_status", "Show/hide the Floating Control HUD, update its live step caption, or check whether the user tapped Pause / Take Over.", {
    visible: z.boolean().optional(),
    caption: z.string().optional(),
    phase: z.enum(["IDLE", "OBSERVING", "ACTING", "LISTENING", "SPEAKING", "PAUSED", "ERROR"]).optional(),
}, async ({ visible, caption, phase }) => {
    const res = await artemis.updateHud({ visible, caption, phase });
    if (res) {
        return {
            content: [{ type: "text", text: JSON.stringify(res, null, 2) }],
            isError: !res.ok,
        };
    }
    return {
        content: [
            {
                type: "text",
                text: "android_hud_status requires Antigravity ARTEMIS Control Accessibility Service to be enabled.",
            },
        ],
        isError: true,
    };
});
server.tool("android_screenshot", "Capture the current Android screen image (uses ARTEMIS Accessibility on Android 11+, falls back to su/Shizuku screencap).", {}, async () => {
    const obs = await artemis.observe({ annotateSom: false, includeScreenshot: true, maxWidth: 1080 });
    if (obs?.ok && obs.screenshotBase64 && obs.mimeType) {
        return {
            content: [
                {
                    type: "image",
                    data: obs.screenshotBase64,
                    mimeType: obs.mimeType,
                },
            ],
        };
    }
    const blocked = await requireElevatedOrExplain("android_screenshot");
    if (blocked) {
        return { content: [{ type: "text", text: blocked }], isError: true };
    }
    const res = await backend.execPrivilegedBinary("screencap -p");
    if (res.exitCode !== 0 || res.stdout.length === 0) {
        return {
            content: [
                {
                    type: "text",
                    text: `screencap failed (exit ${res.exitCode}): ${res.stderr}`,
                },
            ],
            isError: true,
        };
    }
    return {
        content: [
            {
                type: "image",
                data: res.stdout.toString("base64"),
                mimeType: "image/png",
            },
        ],
    };
});
server.tool("android_ui_tree", "Fastest (~30ms) way to inspect native Android screens: returns compact indexed UI nodes with text, contentDesc, flags, and coordinates. Prefer this over android_observe for native apps (Contacts, Settings, WhatsApp); use android_observe only when visual/screenshot context is needed.", {}, async () => {
    const obs = await artemis.observe({ includeScreenshot: false });
    if (obs?.ok) {
        return {
            content: [
                {
                    type: "text",
                    text: JSON.stringify({
                        backend: "artemis_accessibility",
                        foregroundPackage: obs.foregroundPackage,
                        nodeCount: obs.nodeCount,
                        nodes: obs.nodes,
                    }, null, 2),
                },
            ],
        };
    }
    const blocked = await requireElevatedOrExplain("android_ui_tree");
    if (blocked) {
        return { content: [{ type: "text", text: blocked }], isError: true };
    }
    const dumpPath = `/data/local/tmp/agy_ui_dump_${process.pid}_${Date.now()}.xml`;
    const res = await backend.execPrivileged(`uiautomator dump ${dumpPath} >/dev/null 2>&1 && cat ${dumpPath}; rm -f ${dumpPath}`);
    if (res.exitCode !== 0 || !res.stdout.includes("<hierarchy")) {
        return {
            content: [
                {
                    type: "text",
                    text: `uiautomator dump failed: ${formatExecOutput(res.stdout, res.stderr, res.exitCode)}`,
                },
            ],
            isError: true,
        };
    }
    const nodes = parseUiTreeXml(res.stdout);
    return {
        content: [
            {
                type: "text",
                text: JSON.stringify({ backend: "uiautomator", nodeCount: nodes.length, nodes }, null, 2),
            },
        ],
    };
});
server.tool("android_tap", "Tap screen coordinates (x, y) on Android.", {
    x: z.number().int().nonnegative(),
    y: z.number().int().nonnegative(),
}, async ({ x, y }) => {
    const artRes = await artemis.action({ action: "tap", x, y });
    if (artRes) {
        return {
            content: [{ type: "text", text: JSON.stringify(artRes, null, 2) }],
            isError: !artRes.ok,
        };
    }
    const blocked = await requireElevatedOrExplain("android_tap");
    if (blocked)
        return { content: [{ type: "text", text: blocked }], isError: true };
    const res = await backend.execPrivileged(`input tap ${x} ${y}`);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_swipe", "Swipe from (x1, y1) to (x2, y2) over durationMs milliseconds.", {
    x1: z.number().int().nonnegative(),
    y1: z.number().int().nonnegative(),
    x2: z.number().int().nonnegative(),
    y2: z.number().int().nonnegative(),
    durationMs: z.number().int().min(50).max(5000).default(300),
}, async ({ x1, y1, x2, y2, durationMs }) => {
    const artRes = await artemis.action({ action: "swipe", x1, y1, x2, y2, durationMs });
    if (artRes) {
        return {
            content: [{ type: "text", text: JSON.stringify(artRes, null, 2) }],
            isError: !artRes.ok,
        };
    }
    const blocked = await requireElevatedOrExplain("android_swipe");
    if (blocked)
        return { content: [{ type: "text", text: blocked }], isError: true };
    const res = await backend.execPrivileged(`input swipe ${x1} ${y1} ${x2} ${y2} ${durationMs}`);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_type", "Type text into an input field (supports full Unicode/emoji/multiline via ARTEMIS ACTION_SET_TEXT when enabled; falls back to input text).", {
    text: z.string().min(1),
    index: z.number().int().nonnegative().optional(),
    clearFirst: z.boolean().default(true),
}, async ({ text, index, clearFirst }) => {
    const artRes = await artemis.action({
        action: "type",
        text,
        ...(index !== undefined ? { index } : {}),
        clearFirst,
    });
    if (artRes) {
        return {
            content: [{ type: "text", text: JSON.stringify(artRes, null, 2) }],
            isError: !artRes.ok,
        };
    }
    const blocked = await requireElevatedOrExplain("android_type");
    if (blocked)
        return { content: [{ type: "text", text: blocked }], isError: true };
    // Android `input text` treats `%s` as space and requires careful shell escaping.
    const formatted = text.replaceAll(" ", "%s");
    const res = await backend.execPrivileged(`input text ${shellQuote(formatted)}`);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_keyevent", "Send an Android keyevent (e.g. KEYCODE_HOME, KEYCODE_BACK, KEYCODE_ENTER, KEYCODE_APP_SWITCH).", {
    keycode: z.string().regex(/^[A-Z0-9_]+$/),
}, async ({ keycode }) => {
    const globalName = KEYEVENT_TO_GLOBAL[keycode];
    if (globalName) {
        const artRes = await artemis.action({ action: "global", name: globalName });
        if (artRes) {
            return {
                content: [{ type: "text", text: JSON.stringify(artRes, null, 2) }],
                isError: !artRes.ok,
            };
        }
    }
    const blocked = await requireElevatedOrExplain("android_keyevent");
    if (blocked)
        return { content: [{ type: "text", text: blocked }], isError: true };
    const res = await backend.execPrivileged(`input keyevent ${keycode}`);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_launch_app", "Launch an Android application by package name (e.g. com.android.settings).", {
    packageName: z.string().regex(/^[a-zA-Z0-9_.]+$/),
    activity: z.string().regex(/^[a-zA-Z0-9_.$]+$/).optional(),
}, async ({ packageName, activity }) => {
    if (!activity) {
        const artRes = await artemis.action({ action: "launch_app", packageName });
        if (artRes) {
            return {
                content: [{ type: "text", text: JSON.stringify(artRes, null, 2) }],
                isError: !artRes.ok,
            };
        }
    }
    const blocked = await requireElevatedOrExplain("android_launch_app");
    if (blocked)
        return { content: [{ type: "text", text: blocked }], isError: true };
    const cmd = activity
        ? `am start -n ${shellQuote(`${packageName}/${activity}`)}`
        : `monkey -p ${shellQuote(packageName)} -c android.intent.category.LAUNCHER 1`;
    const res = await backend.execPrivileged(cmd);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_list_apps", "List installed Android packages (third-party by default, or all packages).", {
    includeSystem: z.boolean().default(false),
}, async ({ includeSystem }) => {
    const blocked = await requireElevatedOrExplain("android_list_apps");
    if (blocked)
        return { content: [{ type: "text", text: blocked }], isError: true };
    const flag = includeSystem ? "" : "-3";
    const res = await backend.execPrivileged(`pm list packages ${flag} | sed 's/^package://' | sort`);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_shell", "Execute an Android shell command using the highest available privilege backend (su -> Shizuku rish -> sh).", {
    command: z.string().min(1),
    timeoutMs: z.number().int().min(1000).max(60_000).default(15_000),
}, async ({ command, timeoutMs }) => {
    const level = await backend.detect();
    const res = await backend.execPrivileged(command, timeoutMs);
    return {
        content: [
            {
                type: "text",
                text: `[backend=${level}]\n${formatExecOutput(res.stdout, res.stderr, res.exitCode)}`,
            },
        ],
        isError: res.exitCode !== 0,
    };
});
server.tool("android_notify", "Post an Android notification (via Termux:API or `cmd notification` on root/Shizuku).", {
    title: z.string().min(1),
    content: z.string().min(1),
}, async ({ title, content }) => {
    const level = await backend.detect();
    if (level === "termux-api") {
        const res = await backend.execPrivileged(`termux-notification --title ${shellQuote(title)} --content ${shellQuote(content)}`);
        return {
            content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
            isError: res.exitCode !== 0,
        };
    }
    if (level === "root" || level === "shizuku") {
        const res = await backend.execPrivileged(`cmd notification post -S bigtext -t ${shellQuote(title)} agy_mobile ${shellQuote(content)}`);
        return {
            content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
            isError: res.exitCode !== 0,
        };
    }
    return {
        content: [{ type: "text", text: "No notification backend (Termux:API, Shizuku, or root) available." }],
        isError: true,
    };
});
server.tool("android_clipboard", "Get or set the Android clipboard text via Termux:API.", {
    action: z.enum(["get", "set"]),
    text: z.string().optional(),
}, async ({ action, text }) => {
    if (action === "get") {
        const res = await backend.execPrivileged("termux-clipboard-get");
        return {
            content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
            isError: res.exitCode !== 0,
        };
    }
    const res = await backend.execPrivileged(`termux-clipboard-set ${shellQuote(text ?? "")}`);
    return {
        content: [{ type: "text", text: formatExecOutput(res.stdout, res.stderr, res.exitCode) }],
        isError: res.exitCode !== 0,
    };
});
const transport = new StdioServerTransport();
await server.connect(transport);
