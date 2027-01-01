import type { EnvironmentConnectionSummary } from "@t3tools/client-runtime/state/presentation";
import type { EnvironmentId } from "@t3tools/contracts/baseSchemas";

export const HIDE_OFFLINE_DELAY_MS = 20_000;

export interface OfflineMachines {
  /** Unreachable machines still inside the delay, with when that started. */
  readonly since: ReadonlyMap<EnvironmentId, number>;
  readonly hidden: ReadonlySet<EnvironmentId>;
  /** When the next machine hides, if nothing changes. */
  readonly nextAt: number | null;
}

export const NO_OFFLINE_MACHINES: OfflineMachines = {
  since: new Map(),
  hidden: new Set(),
  nextAt: null,
};

/**
 * A machine hides once it has been unreachable for the delay while the app was open and another
 * machine answered: with none answering, the phone's own network is the likelier cause. It stays
 * hidden until it connects, or until it needs the user (approval, sign-in, an update).
 */
export function stepOfflineMachines(
  previous: OfflineMachines,
  environments: ReadonlyArray<
    Pick<
      EnvironmentConnectionSummary,
      "environmentId" | "isEnabled" | "connectionState" | "awaitingApproval"
    >
  >,
  now: number,
  appOpen: boolean,
): OfflineMachines {
  const counting =
    appOpen && environments.some((machine) => machine.connectionState === "connected");
  const since = new Map<EnvironmentId, number>();
  const hidden = new Set<EnvironmentId>();
  for (const machine of environments) {
    const { environmentId: id, connectionState: phase } = machine;
    if (!machine.isEnabled || machine.awaitingApproval === true) continue;
    if (phase === "connected" || phase === "error" || phase === "unsupported") continue;
    if (previous.hidden.has(id)) {
      hidden.add(id);
    } else if (counting && (phase === "connecting" || phase === "reconnecting")) {
      const start = previous.since.get(id) ?? now;
      if (now - start >= HIDE_OFFLINE_DELAY_MS) hidden.add(id);
      else since.set(id, start);
    }
  }
  const sameHidden =
    hidden.size === previous.hidden.size && [...hidden].every((id) => previous.hidden.has(id));
  return {
    since,
    hidden: sameHidden ? previous.hidden : hidden,
    nextAt: since.size === 0 ? null : Math.min(...since.values()) + HIDE_OFFLINE_DELAY_MS,
  };
}
