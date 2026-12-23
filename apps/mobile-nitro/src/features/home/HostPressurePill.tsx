import { useAtomValue } from "@effect/atom-react";
import { minuteTick } from "@t3tools/client-runtime/clock";
import { scopeThreadRef } from "@t3tools/client-runtime/environment";
import {
  canHideHostPressureUntilClear,
  type HostPressureHide,
  hideHostPressure,
  hostPressureExplanation,
  hostPressureSummary,
  hostPressureTitle,
  macOSMemoryMessage,
  shownHostPressureKinds,
} from "@t3tools/client-runtime/host-pressure-dismissals";
import { hostReportsMoveBlockers, threadCanMoveNow } from "@t3tools/client-runtime/state/peerLinks";
import { isAtomCommandInterrupted, runAtomCommand } from "@t3tools/client-runtime/state/runtime";
import type { EnvironmentId, RunId } from "@t3tools/contracts/baseSchemas";
import {
  HOST_PRESSURE_KINDS,
  hostPressureRanking,
  type HostPressure,
  type HostPressureAgent,
  type HostPressureKind,
} from "@t3tools/contracts/resourceTelemetry";
import { formatBytes } from "@t3tools/shared/formatBytes";
import * as Atom from "effect/reactivity/Atom";
import { msg } from "gt-i18n";
import {
  createContext,
  use,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from "react";
import { type StackNavigationProp, useNavigation } from "nitro-ui-navigation";
import {
  AnimationCurve,
  LongPressGestureRecognizer,
  ScrollView,
  ScrollViewContent,
  Text,
  View,
  type ViewRef,
} from "nitro-ui-renderer";

import { m as mNow, useMessages } from "../../i18n/messages.ts";
import { environmentPresentations } from "../../state/environments.ts";
import { orchestrationEnvironment } from "../../state/orchestration.ts";
import { useCanMoveThreads } from "../../state/peerLinks.ts";
import {
  preferencesAtom,
  preferencesLoadedAtom,
  readPreferences,
  savePreferences,
} from "../../state/preferences.ts";
import { appAtomRegistry } from "../../state/registry.ts";
import { useIsFocused } from "../../lib/screenState.ts";
import { environmentServerConfigsAtom } from "../../state/threadList.ts";
import type { DetailRoutes } from "../../routes.ts";
import { environmentThreadShells } from "../../state/threads.ts";
import { Icon } from "../../ui/Icon.tsx";
import { Pressable } from "../../ui/Pressable.tsx";
import { useComposeButtonRow, useFloatingBottom } from "../../ui/bottomInsets.ts";
import { useSafeArea } from "../../ui/safeArea.ts";
import { useTheme } from "../../ui/theme.ts";
import { alert, confirm, setComposeFabTucked } from "../../ui/uikit.ts";
import { StoreUpdatePill, useOfferedStoreUpdate } from "../appStore/StoreUpdatePill.tsx";
import { hostPressureAgentUsage } from "./hostPressureAgentUsage.ts";

export type OpenThread = (target: {
  readonly environmentId: EnvironmentId;
  readonly threadId: import("@t3tools/contracts/baseSchemas").ThreadId;
  readonly title?: string;
}) => void;

type Strained = {
  readonly environmentId: EnvironmentId;
  readonly label: string;
  readonly pressure: HostPressure;
  readonly kinds: ReadonlyArray<HostPressureKind>;
  readonly canForceStop: boolean;
  readonly canMove: boolean;
};

const NO_THREAD = Atom.make(null);

function useNowMinuteMs(): number {
  const minute = useSyncExternalStore(
    minuteTick.subscribe,
    minuteTick.getSnapshot,
    minuteTick.getSnapshot,
  );
  return Date.parse(`${minute}:00Z`);
}

const GUTTER = 16;
const PILL_HEIGHT = 44;
const ENTER_SECONDS = 0.2;
/** Springs without bounce: about 94% of the way at this time, then a glide to rest. */
const OPEN_SECONDS = 0.22;
const CLOSE_SECONDS = 0.1;
const CLOSE_REST_SECONDS = CLOSE_SECONDS * 1.8;
const DISMISS_SECONDS = 0.1;
/** By now a closing card has shrunk clear of the compose button. */
const COMPOSE_RETURN_MS = 95;

/**
 * Android lays the screen out once after a commit, putting views at their final frames. An animation
 * already running would show that for a frame, so it starts on the frame after.
 */
function afterLayoutPass(start: () => void): () => void {
  let frame = requestAnimationFrame(() => {
    frame = requestAnimationFrame(start);
  });
  return () => cancelAnimationFrame(frame);
}

// Leaving the warning for another screen collapses it, as opening a thread does.
const CollapseWarning = createContext<() => void>(() => {});

/**
 * apps/mobile's HostPressurePill: one warning pill however many machines are strained. It shares
 * the compose button's row where that button floats over the list. Opening grows it into a card with
 * the CPU/memory/disk breakdown, per-agent usage, Force stop, and hide options.
 */
export function HostPressurePill(props: {
  readonly onOpenThread: OpenThread;
  readonly onClearanceChange?: (clearance: number) => void;
}) {
  const composeRow = useComposeButtonRow();
  const floatingBottom = useFloatingBottom(12);
  const bottom = composeRow?.bottom ?? floatingBottom;
  const height = composeRow?.height ?? PILL_HEIGHT;
  const configs = useAtomValue(environmentServerConfigsAtom);
  const presentations = useAtomValue(environmentPresentations.presentationsAtom);
  const loaded = useAtomValue(preferencesLoadedAtom);
  const dismissals = useAtomValue(preferencesAtom, (prefs) => prefs.hostPressureDismissals);
  const now = useNowMinuteMs();

  const strained: Strained[] = [];
  if (loaded) {
    for (const [environmentId, config] of configs) {
      const pressure = config.hostPressure;
      const connected = presentations.get(environmentId)?.connection.phase === "connected";
      if (!connected || pressure === undefined) continue;
      const kinds = shownHostPressureKinds(dismissals, { environmentId, pressure }, now);
      if (kinds.length > 0) {
        strained.push({
          environmentId,
          label: config.environment.label,
          pressure,
          kinds,
          canForceStop: config.environment.capabilities.threadForceStop === true,
          canMove: hostReportsMoveBlockers(config),
        });
      }
    }
  }
  const visible = strained.length > 0;
  // With no machine to warn about, the slot offers a store update.
  const storeUpdate = useOfferedStoreUpdate();
  const storeClearance = storeUpdate === null ? 0 : floatingBottom + PILL_HEIGHT + 8;
  const clearance = visible ? bottom + height + 8 : storeClearance;
  const { onClearanceChange } = props;
  useEffect(() => {
    onClearanceChange?.(clearance);
  }, [clearance, onClearanceChange]);

  if (!visible) return storeUpdate === null ? null : <StoreUpdatePill update={storeUpdate} />;
  return (
    <WarningCard
      strained={strained}
      bottom={bottom}
      height={height}
      besideWidth={composeRow?.end}
      onOpenThread={props.onOpenThread}
    />
  );
}

function WarningCard(props: {
  readonly strained: ReadonlyArray<Strained>;
  readonly bottom: number;
  readonly height: number;
  /** What the compose button takes from the end of the pill's row, if it is there. */
  readonly besideWidth: number | undefined;
  readonly onOpenThread: OpenThread;
}) {
  const { strained, besideWidth } = props;
  const theme = useTheme();
  const m = useMessages();
  const insets = useSafeArea("left", "right");
  const focused = useIsFocused();
  // The card stays laid out open while it shrinks, and collapses once it has.
  const [phase, setPhase] = useState<"closed" | "open" | "closing">("closed");
  const cardRef = useRef<ViewRef | null>(null);
  const chevronRef = useRef<ViewRef | null>(null);
  const bodyRef = useRef<ViewRef | null>(null);
  const pillFrame = useRef<ReturnType<ViewRef["getFrame"]> | null>(null);
  const resize = useRef<ReturnType<ViewRef["animate"]> | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const composeReturn = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  const open = () => {
    pillFrame.current = cardRef.current?.getFrame() ?? null;
    setPhase("open");
  };
  const close = () => setPhase((current) => (current === "open" ? "closing" : current));

  useLayoutEffect(() => {
    const card = cardRef.current;
    if (card === null) return;
    card.opacity = 0;
    card.setScale(0.9, 0.9, 1);
    card
      .animate(ENTER_SECONDS, AnimationCurve.EaseOut, () => {
        card.opacity = 1;
        card.setScale(1, 1, 1);
      })
      .startAnimation();
    return () => clearTimeout(timer.current);
  }, []);

  // Layout has already run, so the card holds its new frame: put the pill's back and grow from it.
  useLayoutEffect(() => {
    const card = cardRef.current;
    const chevron = chevronRef.current;
    const body = bodyRef.current;
    const pill = pillFrame.current;
    if (card === null || chevron === null) return;
    // Its last frame can land after the phase it belongs to, over what this one sets.
    resize.current?.stopAnimation(true);
    resize.current = null;
    if (phase === "closed" || body === null || pill === null) {
      chevron.setTranslation(0, 0, 0);
      chevron.setRotation(0);
      return;
    }
    const full = card.getFrame();
    const showPill = () => {
      card.setFrame(pill);
      chevron.setTranslation(pill.width - full.width, 0, 0);
      chevron.setRotation(0);
      body.opacity = 0;
    };
    const showFull = () => {
      card.setFrame(full);
      chevron.setTranslation(0, 0, 0);
      chevron.setRotation(180);
      body.opacity = 1;
    };
    if (phase === "open") {
      showPill();
      return afterLayoutPass(() => {
        resize.current = card.animateSpring(OPEN_SECONDS, 1, showFull);
        resize.current.startAnimation();
      });
    }
    return afterLayoutPass(() => {
      resize.current = card.animateSpring(CLOSE_SECONDS, 1, showPill);
      resize.current.startAnimation();
      timer.current = setTimeout(() => setPhase("closed"), CLOSE_REST_SECONDS * 1000);
    });
  }, [phase]);

  const coversCompose = phase === "open" && focused && besideWidth !== undefined;
  useLayoutEffect(() => {
    if (!coversCompose) return;
    clearTimeout(composeReturn.current);
    setComposeFabTucked(true);
    return () => {
      composeReturn.current = setTimeout(() => setComposeFabTucked(false), COMPOSE_RETURN_MS);
    };
  }, [coversCompose]);

  // Touching anything else closes the card. A tap recognizer would ripple over the whole list.
  const outsideTouch = useMemo(() => {
    const touch = new LongPressGestureRecognizer();
    touch.minimumPressDuration = 0.01;
    touch.onLongPress = () => setPhase((current) => (current === "open" ? "closing" : current));
    return [touch];
  }, []);

  const only = strained.length === 1 ? strained[0]! : null;
  const title = m(
    only === null ? hostPressureSummary(strained) : hostPressureTitle(only.kinds[0]!, only.label),
  );
  const canHideUntilClear = canHideHostPressureUntilClear(strained);

  const hide = (choice: HostPressureHide) => {
    const card = cardRef.current;
    card
      ?.animate(DISMISS_SECONDS, AnimationCurve.EaseIn, () => {
        card.opacity = 0;
        card.setScale(0.95, 0.95, 1);
      })
      .startAnimation();
    clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      setPhase("closed");
      void savePreferences({
        hostPressureDismissals: hideHostPressure(
          readPreferences().hostPressureDismissals,
          strained,
          choice,
          Date.now(),
        ),
      }).finally(() => {
        // Still mounted when a machine has since come under another kind of pressure.
        const remaining = cardRef.current;
        if (remaining === null) return;
        remaining.opacity = 1;
        remaining.setScale(1, 1, 1);
      });
    }, DISMISS_SECONDS * 1000);
  };

  const openThread: OpenThread = (target) => {
    close();
    props.onOpenThread(target);
  };
  const expanded = phase !== "closed";
  const radius = besideWidth === undefined ? 22 : 16;

  return (
    <>
      {phase === "open" ? (
        <View
          layout={{ position: "absolute", left: 0, right: 0, top: 0, bottom: 0 }}
          gestureRecognizers={outsideTouch}
        />
      ) : null}
      <View
        ref={cardRef}
        layout={{
          position: "absolute",
          left: insets.left + GUTTER,
          right: insets.right + (expanded || besideWidth === undefined ? GUTTER : besideWidth + 12),
          bottom: props.bottom,
          borderWidth: 1,
          overflow: "hidden",
        }}
        style={{
          background: theme.warningBackground,
          borderColor: theme.warningBorder,
          cornerRadius: radius,
        }}
      >
        <Pressable
          onPress={phase === "closed" ? open : close}
          layout={{
            height: props.height - 2,
            flexDirection: "row",
            alignItems: "center",
            gap: 8,
            paddingLeft: 14,
            paddingRight: 12,
          }}
        >
          <Icon name="exclamationmark.triangle" size={14} color={theme.warningForeground} />
          <Text
            fontSize={13}
            fontWeight="medium"
            color={theme.warningForeground}
            numberOfLines={1}
            iosRenderer="label"
            layout={{ flex: 1, minWidth: 0 }}
          >
            {title}
          </Text>
          <View ref={chevronRef}>
            <Icon name="chevron.up" size={11} color={theme.warningForeground} />
          </View>
        </Pressable>
        {expanded ? (
          <View
            ref={bodyRef}
            layout={{ overflow: "hidden" }}
            style={{
              background: theme.cardAlt,
              // Inside the card's border, which square corners would cover.
              cornerRadius: radius - 1,
              maskedCorners: ["bottomLeft", "bottomRight"],
            }}
          >
            <View layout={{ height: 1 }} style={{ background: theme.borderSubtle }} />
            <View layout={{ paddingLeft: 14, paddingRight: 14, paddingTop: 4 }}>
              {/* Nitro defaults to flex: 1, which collapses inside this auto-height warning. */}
              <ScrollView
                contentInsetAdjustmentBehavior="never"
                isNestedScrollingEnabled
                layout={{ flex: 0, maxHeight: 280 }}
              >
                <ScrollViewContent layout={{ gap: 4, paddingTop: 8 }}>
                  <CollapseWarning value={close}>
                    {only === null ? (
                      <MachinesDetails strained={strained} onOpenThread={openThread} />
                    ) : (
                      <SingleMachineDetails
                        entry={only}
                        machineName={only.label}
                        onOpenThread={openThread}
                      />
                    )}
                  </CollapseWarning>
                </ScrollViewContent>
              </ScrollView>
            </View>
            <View layout={{ height: 1 }} style={{ background: theme.borderSubtle }} />
            <View
              layout={{
                flexDirection: "row",
                flexWrap: "wrap",
                alignItems: "center",
                columnGap: 18,
                paddingLeft: 14,
                paddingRight: 14,
              }}
            >
              <Text fontSize={13} color={theme.muted}>
                {m(msg("Hide"))}
              </Text>
              {canHideUntilClear ? (
                <HideOption label={m(msg("Until it clears"))} onPress={() => hide("untilClear")} />
              ) : null}
              <HideOption label={m(msg("1 hour"))} onPress={() => hide("hour")} />
              <HideOption label={m(msg("Tomorrow"))} onPress={() => hide("tomorrow")} />
            </View>
          </View>
        ) : null}
      </View>
    </>
  );
}

function HideOption(props: { readonly label: string; readonly onPress: () => void }) {
  const theme = useTheme();
  return (
    <Pressable onPress={props.onPress} layout={{ minHeight: 44, justifyContent: "center" }}>
      <Text fontSize={13} fontWeight="medium" color={theme.primaryText}>
        {props.label}
      </Text>
    </Pressable>
  );
}

function SingleMachineDetails(props: {
  readonly entry: Strained;
  readonly machineName: string | null;
  readonly onOpenThread: OpenThread;
}) {
  const theme = useTheme();
  const m = useMessages();
  const { pressure } = props.entry;
  return (
    <>
      {props.entry.kinds.map((kind) => (
        <View key={kind} layout={{ gap: 4 }}>
          {props.entry.kinds.length > 1 ? (
            <Text fontSize={13} fontWeight="medium" color={theme.foreground}>
              {m(hostPressureTitle(kind, props.machineName))}
            </Text>
          ) : null}
          <Text fontSize={13} lineHeight={18} color={theme.muted}>
            {m(hostPressureExplanation(kind, pressure, formatBytes))}
          </Text>
        </View>
      ))}
      <AgentRows entry={props.entry} onOpenThread={props.onOpenThread} />
    </>
  );
}

function MachinesDetails(props: {
  readonly strained: ReadonlyArray<Strained>;
  readonly onOpenThread: OpenThread;
}) {
  const theme = useTheme();
  const m = useMessages();
  const kinds = HOST_PRESSURE_KINDS.filter((kind) =>
    props.strained.some((entry) => entry.kinds.includes(kind)),
  );
  return (
    <>
      {kinds.map((kind) => (
        <View key={kind} layout={{ gap: 4 }}>
          {kinds.length > 1 ? (
            <Text fontSize={13} color={theme.foreground}>
              {m(hostPressureTitle(kind, null))}
            </Text>
          ) : null}
          <Text fontSize={13} lineHeight={18} color={theme.muted}>
            {m(hostPressureExplanation(kind, null, formatBytes))}
          </Text>
        </View>
      ))}
      {props.strained.map((entry) => (
        <View key={entry.environmentId} layout={{ gap: 8 }}>
          <View layout={{ height: 1 }} style={{ background: theme.border }} />
          <View layout={{ gap: 2 }}>
            <Text fontSize={13} fontWeight="medium" color={theme.foreground}>
              {entry.label}
            </Text>
            {kinds.length > 1 ? (
              <Text fontSize={12} color={theme.muted}>
                {entry.kinds.map((kind) => m(hostPressureTitle(kind, null))).join(" · ")}
              </Text>
            ) : null}
          </View>
          {entry.kinds.includes("memory") && entry.pressure.macOSMemory ? (
            <Text fontSize={13} lineHeight={18} color={theme.muted}>
              {m(macOSMemoryMessage(entry.pressure.macOSMemory, formatBytes))}
            </Text>
          ) : null}
          <AgentRows entry={entry} onOpenThread={props.onOpenThread} />
        </View>
      ))}
    </>
  );
}

function AgentRows(props: { readonly entry: Strained; readonly onOpenThread: OpenThread }) {
  const rankedBy = hostPressureRanking(props.entry.pressure);
  return (
    <View>
      {props.entry.pressure.heaviestAgents.map((agent, index) => (
        <HostPressureAgentRow
          key={agent.threadId ?? `${agent.agent}:${index}`}
          environmentId={props.entry.environmentId}
          agent={agent}
          rankedBy={rankedBy}
          canForceStop={props.entry.canForceStop}
          canMove={props.entry.canMove}
          onOpenThread={props.onOpenThread}
        />
      ))}
    </View>
  );
}

function HostPressureAgentRow(props: {
  readonly environmentId: EnvironmentId;
  readonly agent: HostPressureAgent;
  readonly rankedBy: "memory" | "cpu";
  readonly canForceStop: boolean;
  readonly canMove: boolean;
  readonly onOpenThread: OpenThread;
}) {
  const theme = useTheme();
  const m = useMessages();
  const threadId = props.agent.threadId;
  const thread = useAtomValue(
    threadId === null
      ? NO_THREAD
      : environmentThreadShells.quietThreadShellAtom(scopeThreadRef(props.environmentId, threadId)),
  );
  const permitted = useAtomValue(
    orchestrationEnvironment.forceStopThread.permissionAtom(props.environmentId),
  );
  const [stopping, setStopping] = useState(false);
  const navigation = useNavigation<StackNavigationProp<DetailRoutes>>();
  const collapseWarning = use(CollapseWarning);
  const canMove =
    useCanMoveThreads(props.environmentId) &&
    props.canMove &&
    thread !== null &&
    threadCanMoveNow(thread);
  const name =
    thread?.title ??
    (threadId === null ? m(msg`${{ agent: props.agent.agent }} (shared)`) : props.agent.agent);
  const usage = hostPressureAgentUsage(m, props.agent, props.rankedBy);

  const forceStop = async (target: NonNullable<typeof threadId>, runId: RunId | null) => {
    setStopping(true);
    const result = await runAtomCommand(
      appAtomRegistry,
      orchestrationEnvironment.forceStopThread,
      {
        environmentId: props.environmentId,
        input: runId === null ? { threadId: target } : { threadId: target, runId },
      },
      { reportFailure: false },
    );
    setStopping(false);
    if (result._tag === "Failure" && !isAtomCommandInterrupted(result)) {
      alert(mNow(msg("Could not force stop the agent")), "");
    }
  };

  return (
    <View layout={{ flexDirection: "row", alignItems: "center", gap: 10 }}>
      <Pressable
        onPress={() => {
          if (threadId !== null) {
            props.onOpenThread({
              environmentId: props.environmentId,
              threadId,
              title: name,
            });
          }
        }}
        layout={{ flex: 1, minWidth: 0, minHeight: 48, justifyContent: "center" }}
      >
        <Text fontSize={13} color={theme.foreground} numberOfLines={1} iosRenderer="label">
          {name}
        </Text>
      </Pressable>
      <Text fontSize={13} color={theme.muted}>
        {usage}
      </Text>
      {threadId !== null && canMove ? (
        <Pressable
          layout={{ minWidth: 48, minHeight: 48, alignItems: "center", justifyContent: "center" }}
          onPress={() => {
            collapseWarning();
            navigation.push("ThreadHandoff", { environmentId: props.environmentId, threadId });
          }}
        >
          <Text fontSize={13} fontWeight="medium" color={theme.foreground}>
            {m(msg("Move"))}
          </Text>
        </Pressable>
      ) : null}
      {threadId !== null && props.canForceStop && permitted ? (
        <Pressable
          onPress={() => {
            if (stopping) return;
            const latestRun = thread?.latestRun ?? null;
            const runId =
              latestRun !== null && latestRun.status !== "queued" ? latestRun.runId : null;
            void confirm({
              title: m(msg("Force stop the agent?")),
              message: m(msg`Force stop kills ${{ name }}'s processes and ends its turn.`),
              confirmText: m(msg("Force stop")),
              destructive: true,
            }).then((confirmed) => {
              if (confirmed) void forceStop(threadId, runId);
            });
          }}
          layout={{ minHeight: 48, justifyContent: "center" }}
          style={{ opacity: stopping ? 0.5 : 1 }}
        >
          <Text fontSize={13} fontWeight="medium" color={theme.danger}>
            {stopping ? m(msg("Stopping...")) : m(msg("Force stop"))}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}
