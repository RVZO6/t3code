// oxlint-disable t3code/no-untranslated-copy -- Personal build only; keeps upstream's catalogs untouched.
import { useAtomValue } from "@effect/atom-react";
import type { EnvironmentId } from "@t3tools/contracts/baseSchemas";
import * as Atom from "effect/reactivity/Atom";
import { useMemo } from "react";

import { useAtomValueWhileVisible } from "../../lib/useAtomValueWhileVisible.ts";
import { currentAppState, onAppStateChange } from "../../platform/deviceSignals.ts";
import { preferencesAtom, savePreferences } from "../../state/preferences.ts";
import { workspaceConnections } from "../../state/threadList.ts";
import { filterGroup, type FilterGroup } from "../../ui/NavigationBar.tsx";
import { NO_OFFLINE_MACHINES, stepOfflineMachines } from "./hideOfflineMachines.logic.ts";

const appOpenAtom = Atom.make((get) => {
  get.addFinalizer(onAppStateChange((state) => get.setSelf(state !== "background")));
  return currentAppState() !== "background";
}).pipe(Atom.keepAlive, Atom.withLabel("nitro-plus:app-open"));

// Outlives the atom's rebuilds.
let machines = NO_OFFLINE_MACHINES;

/** Runs with the switch off too, so turning it on hides a machine that is already offline. */
const offlineMachineIdsAtom = Atom.make((get) => {
  machines = stepOfflineMachines(
    machines,
    get(workspaceConnections.environmentsAtom),
    Date.now(),
    get(appOpenAtom),
  );
  if (machines.nextAt !== null) {
    const timer = setTimeout(() => get.refreshSelf(), Math.max(0, machines.nextAt - Date.now()));
    get.addFinalizer(() => clearTimeout(timer));
  }
  return machines.hidden;
}).pipe(Atom.keepAlive, Atom.withLabel("nitro-plus:offline-machines"));

const NOTHING_HIDDEN: ReadonlySet<EnvironmentId> = new Set();
const NO_FILTERS: ReadonlyArray<FilterGroup> = [];

/** The Chats list without the threads of offline machines, unless one machine is picked. */
export function useHideOfflineMachines<
  Thread extends { readonly environmentId: EnvironmentId; readonly archivedAt: unknown },
>(threads: ReadonlyArray<Thread>, environmentFilter: EnvironmentId | "all", visible: boolean) {
  const enabled = useAtomValue(
    preferencesAtom,
    (preferences) => preferences.hideOfflineMachines === true,
  );
  const offline = useAtomValueWhileVisible(offlineMachineIdsAtom, visible);
  const hiddenIds = enabled && environmentFilter === "all" ? offline : NOTHING_HIDDEN;
  return useMemo(() => {
    const listedThreads =
      hiddenIds.size === 0
        ? threads
        : threads.filter((thread) => !hiddenIds.has(thread.environmentId));
    const hidesThreads =
      listedThreads !== threads &&
      threads.some((thread) => thread.archivedAt === null && hiddenIds.has(thread.environmentId));
    return {
      hiddenIds,
      listedThreads,
      // The header colors its filter icon while a group is not on its first option.
      hiddenFilters: hidesThreads
        ? [
            filterGroup(
              "Offline machines",
              [
                { value: "show", label: "Show" },
                { value: "hide", label: "Hide" },
              ],
              "hide",
              (value) => void savePreferences({ hideOfflineMachines: value === "hide" }),
            ),
          ]
        : NO_FILTERS,
    };
  }, [threads, hiddenIds]);
}
