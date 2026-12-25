import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { PrivilegeBackend } from "../dist/mcp/privilege-backend.js";
import { parseUiTreeXml } from "../dist/mcp/ui-tree-parser.js";
import { ArtemisClient } from "../dist/mcp/artemis-client.js";
import { parseQuotaPayloads, parseCliQuotaJson } from "../dist/acp-manager.js";

function makeMockRunner(responses) {
  return {
    async run(file, args) {
      const key = `${file} ${args.join(" ")}`;
      if (key in responses) {
        return responses[key];
      }
      return { stdout: "", stderr: "not mocked", exitCode: 1 };
    },
  };
}

const dummyBinaryRunner = {
  async runBinary() {
    return { stdout: Buffer.alloc(0), stderr: "", exitCode: 1 };
  },
};

test("PrivilegeBackend selects root when su -c id returns uid=0", async () => {
  const runner = makeMockRunner({
    "su -c id": { stdout: "uid=0(root) gid=0(root)", stderr: "", exitCode: 0 },
  });
  const backend = new PrivilegeBackend(runner, dummyBinaryRunner, "auto");
  assert.equal(await backend.detect(), "root");
});

test("PrivilegeBackend falls back to shizuku when su fails and rish returns uid=2000", async () => {
  const runner = makeMockRunner({
    "su -c id": { stdout: "", stderr: "permission denied", exitCode: 1 },
    "rish -c id": { stdout: "uid=2000(shell) gid=2000(shell)", stderr: "", exitCode: 0 },
  });
  const backend = new PrivilegeBackend(runner, dummyBinaryRunner, "auto");
  assert.equal(await backend.detect(), "shizuku");
});

test("PrivilegeBackend falls back to termux-api when neither su nor rish is active", async () => {
  const runner = makeMockRunner({
    "which termux-notification": {
      stdout: "/data/data/com.termux/files/usr/bin/termux-notification\n",
      stderr: "",
      exitCode: 0,
    },
  });
  const backend = new PrivilegeBackend(runner, dummyBinaryRunner, "auto");
  assert.equal(await backend.detect(), "termux-api");
});

test("PrivilegeBackend falls back to none when no elevated backend exists", async () => {
  const backend = new PrivilegeBackend(makeMockRunner({}), dummyBinaryRunner, "auto");
  assert.equal(await backend.detect(), "none");
});

test("PrivilegeBackend respects explicit AGY_PRIVILEGE_MODE override", async () => {
  const backend = new PrivilegeBackend(makeMockRunner({}), dummyBinaryRunner, "shizuku");
  assert.equal(await backend.detect(), "shizuku");
});

test("parseUiTreeXml filters empty containers and calculates center coordinates", () => {
  const sampleXml = `<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
  <hierarchy rotation="0">
    <node index="0" text="" class="android.widget.FrameLayout" clickable="false" scrollable="false" bounds="[0,0][1080,2400]">
      <node index="0" text="Settings &amp; Privacy" resource-id="com.android.settings:id/title" class="android.widget.TextView" package="com.android.settings" clickable="true" scrollable="false" enabled="true" bounds="[100,200][500,400]" />
      <node index="1" text="" content-desc="Navigate up" class="android.widget.ImageButton" clickable="true" scrollable="false" enabled="true" bounds="[0,80][120,200]" />
    </node>
  </hierarchy>`;

  const nodes = parseUiTreeXml(sampleXml);
  assert.equal(nodes.length, 2);

  assert.equal(nodes[0].text, "Settings & Privacy");
  assert.equal(nodes[0].className, "TextView");
  assert.equal(nodes[0].clickable, true);
  assert.deepEqual(nodes[0].center, { x: 300, y: 300 });

  assert.equal(nodes[1].contentDesc, "Navigate up");
  assert.deepEqual(nodes[1].center, { x: 60, y: 140 });
});

test("parseQuotaPayloads normalizes buckets, group buckets, proto3 zero quotas, and family slugs", () => {
  const fetchModels = {
    models: {
      "gemini-4-argon-medium": {
        displayName: "Gemini 4 Argon (Medium)",
        quotaInfo: {
          remainingFraction: 0.72,
          resetTime: "2026-11-23T12:00:00Z",
        },
        beyondModelInfo: {
          quotaBucketName: "Gemini Pro",
        },
      },
      "gemini-4-neon-high": {
        displayName: "Gemini 4 Neon (High)",
        quotaInfo: {
          // proto3 omits remainingFraction when 0
          resetTime: "2026-11-23T11:30:00Z",
        },
      },
    },
  };
  const summary = {
    buckets: [
      {
        bucketId: "gemini-pro",
        displayName: "Gemini Pro",
        window: "5h",
        remainingFraction: 0.72,
        resetTime: "2026-11-23T12:00:00Z",
      },
    ],
    groups: [
      {
        displayName: "Partner Models",
        buckets: [
          {
            bucketId: "gemini-pro",
            displayName: "Gemini Pro",
          },
          {
            bucketId: "claude-sonnet",
            displayName: "Claude Sonnet",
            disabled: true,
          },
        ],
      },
    ],
  };

  const parsed = parseQuotaPayloads(fetchModels, summary, { email: "user@example.com" });
  assert.equal(parsed.ok, true);
  assert.equal(parsed.email, "user@example.com");
  assert.equal(parsed.buckets.length, 3);
  assert.equal(parsed.buckets[0].remainingFraction, 0.72);
  assert.equal(parsed.buckets[1].groupName, "Partner Models");
  assert.equal(parsed.buckets[1].disabled, true);
  assert.equal(parsed.buckets[2].bucketId, "gemini-models");
  assert.equal(parsed.buckets[2].groupName, "Gemini Models");
  assert.equal(parsed.buckets[2].remainingFraction, 0.72);
  assert.equal(parsed.models["gemini-4-argon-medium"].remainingFraction, 0.72);
  assert.equal(parsed.models["gemini-4-argon"].remainingFraction, 0.72);
  assert.equal(parsed.models["gemini-4-neon-high"].remainingFraction, 0);
  assert.equal(parsed.models["gemini-4-neon"].remainingFraction, 0);
  assert.ok(parsed.models["__gemini_pool__"]);
});

test("parseCliQuotaJson normalizes weekly and 5h buckets, strips epoch-0 resets, and maps pools", () => {
  const cliOutput = {
    conversation_id: "",
    status: "SUCCESS",
    command: {
      name: "usage",
      data: {
        description: "Within each group, models share a weekly limit and a 5-hour limit.",
        groups: [
          {
            name: "Gemini Models",
            description:
              "Models within this group: Gemini 4 Neon, Gemini 4 Carbon, Gemini 4 Hydrogen, Orchestrator (Neon), Orchestrator (Carbon), Orchestrator (Argon)",
            buckets: [
              {
                id: "gemini-weekly",
                name: "Weekly Limit Remaining",
                description: "You have used some of your weekly limit.",
                window: "weekly",
                remaining_fraction: 0.78,
                reset_time: "2026-12-08T06:37:51Z",
              },
              {
                id: "gemini-5h",
                name: "Five Hour Limit Remaining",
                description: "You have used some of your 5-hour limit.",
                window: "5h",
                remaining_fraction: 0.46,
                reset_time: "2026-12-02T12:09:32Z",
              },
            ],
          },
          {
            name: "Claude and GPT models",
            description: "Models within this group: Claude Opus 5.5, Claude Sonnet 5.5",
            buckets: [
              {
                id: "3p-weekly",
                name: "Weekly Limit Remaining",
                window: "weekly",
                remaining_fraction: 1,
                reset_time: "1970-01-01T00:00:00Z",
              },
              {
                id: "3p-5h",
                name: "Five Hour Limit Remaining",
                window: "5h",
                remaining_fraction: 1,
                reset_time: "1970-01-01T00:00:00Z",
              },
            ],
          },
        ],
      },
    },
  };

  const parsed = parseCliQuotaJson(cliOutput, { email: "dev@example.com" });
  assert.ok(parsed);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.email, "dev@example.com");
  assert.equal(parsed.buckets.length, 4);
  assert.equal(parsed.buckets[0].bucketId, "gemini-weekly");
  assert.equal(parsed.buckets[0].groupName, "Gemini Models");
  assert.equal(parsed.buckets[0].remainingFraction, 0.78);
  assert.equal(parsed.buckets[0].resetTime, "2026-12-08T06:37:51Z");
  assert.equal(parsed.buckets[2].bucketId, "3p-weekly");
  assert.equal(parsed.buckets[2].groupName, "Claude and GPT models");
  assert.equal(parsed.buckets[2].resetTime, undefined);

  assert.equal(parsed.models["__gemini_pool__"].remainingFraction, 0.46);
  assert.equal(parsed.models["__gemini_pool__"].weeklyRemainingFraction, 0.78);
  assert.equal(parsed.models["__gemini_pool__"].weeklyResetTime, "2026-12-08T06:37:51Z");
  assert.equal(parsed.models["orchestrator (neon)"].weeklyRemainingFraction, 0.78);
  assert.equal(parsed.models["__3p_pool__"].remainingFraction, 1);
  assert.equal(parsed.models["__3p_pool__"].weeklyRemainingFraction, 1);
  assert.equal(parsed.models["claude opus 5.5"].remainingFraction, 1);
});

test("parseQuotaPayloads enriches weekly limits from summary groups onto models", () => {
  const fetchModels = {
    models: {
      "claude-opus-5-5-medium": {
        displayName: "Claude Opus 5.5 (Medium)",
        quotaInfo: {
          remainingFraction: 0.9,
          resetTime: "2026-12-02T14:00:00Z",
        },
      },
    },
  };
  const summary = {
    groups: [
      {
        displayName: "Claude and GPT models",
        buckets: [
          {
            bucketId: "3p-weekly",
            displayName: "Weekly Limit Remaining",
            window: "weekly",
            remainingFraction: 0.65,
            resetTime: "2026-12-08T10:00:00Z",
          },
          {
            bucketId: "3p-5h",
            displayName: "Five Hour Limit Remaining",
            window: "5h",
            remainingFraction: 0.9,
            resetTime: "2026-12-02T14:00:00Z",
          },
        ],
      },
    ],
  };

  const parsed = parseQuotaPayloads(fetchModels, summary);
  assert.equal(parsed.models["claude-opus-5-5"].weeklyRemainingFraction, 0.65);
  assert.equal(parsed.models["claude-opus-5-5"].weeklyResetTime, "2026-12-08T10:00:00Z");
  assert.equal(parsed.models["__3p_pool__"].weeklyRemainingFraction, 0.65);
});

test("ArtemisClient sends X-Agy-Token and parses /status, /observe, and /action", async () => {
  const EXPECTED_TOKEN = "test-artemis-token-123";
  const seenHeaders = [];

  const server = http.createServer(async (req, res) => {
    seenHeaders.push({ method: req.method, url: req.url, token: req.headers["x-agy-token"] });
    if (req.headers["x-agy-token"] !== EXPECTED_TOKEN) {
      res.writeHead(403, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: false, error: "Forbidden" }));
      return;
    }
    if (req.method === "GET" && req.url === "/status") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({
        connected: true,
        apiLevel: 34,
        canTakeScreenshot: true,
        foregroundPackage: "com.android.settings",
        lastUiChangeMs: 12345,
      }));
      return;
    }
    if (req.method === "POST" && req.url === "/observe") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({
        ok: true,
        foregroundPackage: "com.android.settings",
        screenWidth: 1080,
        screenHeight: 2400,
        nodeCount: 1,
        nodes: [{
          index: 0,
          text: "About phone",
          className: "TextView",
          clickable: true,
          scrollable: false,
          editable: false,
          enabled: true,
          bounds: { left: 40, top: 200, right: 600, bottom: 300 },
          center: { x: 320, y: 250 },
        }],
        screenshotBase64: "ZmFrZV9qcGVn",
        mimeType: "image/jpeg",
      }));
      return;
    }
    if (req.method === "POST" && req.url === "/action") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, message: "Tapped element #0", method: "ACTION_CLICK" }));
      return;
    }
    res.writeHead(404);
    res.end();
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();

  try {
    const client = new ArtemisClient(port, EXPECTED_TOKEN);
    const status = await client.getStatus();
    assert.equal(status?.connected, true);
    assert.equal(status?.foregroundPackage, "com.android.settings");

    const obs = await client.observe({ annotateSom: true, includeScreenshot: true });
    assert.equal(obs?.ok, true);
    assert.equal(obs?.nodeCount, 1);
    assert.equal(obs?.screenshotBase64, "ZmFrZV9qcGVn");

    const act = await client.action({ action: "tap_element", index: 0 });
    assert.equal(act?.ok, true);
    assert.equal(act?.method, "ACTION_CLICK");

    assert.equal(seenHeaders.every((h) => h.token === EXPECTED_TOKEN), true);

    const badClient = new ArtemisClient(port, "wrong-token");
    assert.equal(await badClient.getStatus(), null);
    assert.equal(await badClient.observe(), null);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test("ArtemisClient returns null cleanly when unconfigured or unreachable", async () => {
  const emptyClient = new ArtemisClient(undefined, undefined);
  assert.equal(emptyClient.isConfigured(), false);
  assert.equal(await emptyClient.getStatus(), null);
  assert.equal(await emptyClient.observe(), null);
  assert.equal(await emptyClient.action({ action: "tap", x: 1, y: 1 }), null);
  assert.equal(await emptyClient.annotate([{ type: "callout", x: 100, y: 200, label: "Hi" }]), null);
  assert.equal(await emptyClient.clearAnnotations(), null);
  assert.equal(await emptyClient.updateHud({ visible: true }), null);
});

test("ArtemisClient supports annotate, clearAnnotations, updateHud, and paused gate", async () => {
  const TOKEN = "hud-test-token";
  const calls = [];
  const server = http.createServer(async (req, res) => {
    calls.push({ method: req.method, url: req.url, token: req.headers["x-agy-token"] });
    if (req.url === "/annotate") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, count: 2 }));
      return;
    }
    if (req.url === "/annotate/clear") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true }));
      return;
    }
    if (req.url === "/hud") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, visible: true, pausedByUser: true, caption: "You're in control" }));
      return;
    }
    if (req.url === "/action") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: false, paused: true, message: "Paused — user took over control." }));
      return;
    }
    res.writeHead(404);
    res.end();
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  try {
    const client = new ArtemisClient(port, TOKEN);
    const annRes = await client.annotate([
      { type: "box", elementIndex: 3, label: "Wi-Fi" },
      { type: "pulse", x: 540, y: 900 },
    ]);
    assert.equal(annRes?.ok, true);
    assert.equal(annRes?.count, 2);

    const clrRes = await client.clearAnnotations();
    assert.equal(clrRes?.ok, true);

    const hudRes = await client.updateHud({ visible: true, caption: "Reviewing" });
    assert.equal(hudRes?.visible, true);
    assert.equal(hudRes?.pausedByUser, true);

    const actRes = await client.action({ action: "tap_text", text: "Send" });
    assert.equal(actRes?.ok, false);
    assert.equal(actRes?.paused, true);
    assert.equal(calls.every((c) => c.token === TOKEN), true);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test("ArtemisClient action passes through closed-loop screenSummary fields", async () => {
  const TOKEN = "closed-loop-token";
  const server = http.createServer((req, res) => {
    if (req.url === "/action" && req.headers["x-agy-token"] === TOKEN) {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({
        ok: true,
        message: "Found and tapped \"Mr. X\" (#4) after 3 scrolls",
        method: "scrollToText+tap",
        foregroundPackage: "com.samsung.android.app.contacts",
        nodeCount: 12,
        screenSummary: "[Screen: contacts | 12 nodes]\n#0 [TextView] \"Mr. X\"",
      }));
      return;
    }
    res.writeHead(404);
    res.end();
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  try {
    const client = new ArtemisClient(port, TOKEN);
    const res = await client.action({ action: "scroll_to_text", text: "Mr. X", tapWhenFound: true });
    assert.equal(res?.ok, true);
    assert.equal(res?.method, "scrollToText+tap");
    assert.equal(res?.foregroundPackage, "com.samsung.android.app.contacts");
    assert.equal(res?.nodeCount, 12);
    assert.ok(res?.screenSummary?.includes("Mr. X"));
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});
