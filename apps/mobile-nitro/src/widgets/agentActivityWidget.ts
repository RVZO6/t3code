import { m, type MessageResolver } from "../i18n/messages.ts";
import { t3Platform } from "../platform/native.ts";
import {
  buildAgentActivityWidgetPayload,
  type AgentActivityWidgetSource,
} from "./agentActivityWidgetTimeline.ts";
import type { WidgetTheme } from "./widgetTheme.ts";

export {
  AGENT_ACTIVITY_WIDGET_STALE_AFTER_MS,
  agentActivityText,
  type AgentActivityWidgetSource,
} from "./agentActivityWidgetTimeline.ts";

let lastPublished: {
  readonly source: AgentActivityWidgetSource;
  readonly publishedAt: number;
} | null = null;

let readTheme: (() => WidgetTheme) | undefined;

/** The colors the next publish carries; republish to show them. */
export function setAgentActivityWidgetTheme(read: () => WidgetTheme): void {
  readTheme = read;
}

export function publishAgentActivityWidget(
  source: AgentActivityWidgetSource,
  resolve: MessageResolver = m,
): void {
  const now = Date.now();
  lastPublished = { source, publishedAt: now };
  writeAgentActivityWidget(source, now, resolve);
}

export function republishAgentActivityWidget(resolve: MessageResolver = m): void {
  if (lastPublished === null) return;
  writeAgentActivityWidget(lastPublished.source, lastPublished.publishedAt, resolve);
}

function writeAgentActivityWidget(
  source: AgentActivityWidgetSource,
  now: number,
  resolve: MessageResolver,
): void {
  try {
    const { props, expiries } = buildAgentActivityWidgetPayload(source, now, resolve);
    t3Platform().setWidgetSnapshot(
      "AgentActivity",
      JSON.stringify({ ...props, theme: readTheme?.() }),
      expiries,
    );
  } catch {
    // Non-fatal in test/headless environments without native widget host.
  }
}
