import {
  projectHasReadyProvider,
  resolveNewThreadProject,
} from "@t3tools/client-runtime/state/new-thread-project";
import { isScratchProject } from "@t3tools/client-runtime/state/projects";
import type {
  EnvironmentProject,
  EnvironmentThreadShell,
} from "@t3tools/client-runtime/state/shell";
import type { EnvironmentId } from "@t3tools/contracts/baseSchemas";
import * as Atom from "effect/reactivity/Atom";

import { environmentCatalog } from "./environments.ts";
import { readPreferences } from "./preferences.ts";
import { appAtomRegistry } from "./registry.ts";
import {
  connectedEnvironmentIdsAtom,
  environmentOperateScopesAtom,
  environmentServerConfigsAtom,
  workspaceConnections,
} from "./threadList.ts";
import { environmentProjects, environmentThreadShells } from "./threads.ts";

/** Every enabled environment, as apps/mobile's new task offers; an offline one queues the thread. */
export const newChatTargetsAtom = Atom.make((get) =>
  get(workspaceConnections.environmentsAtom).flatMap((environment) =>
    environment.isEnabled
      ? [
          {
            environmentId: environment.environmentId,
            label: environment.environmentLabel,
            connected: environment.connectionState === "connected",
            pinned: environment.isPinned,
          },
        ]
      : [],
  ),
).pipe(Atom.withLabel("nitro:new-chat-targets"));

/** The machine a draft runs on: its own while that is offered, else the first connected, else the first. */
export function newChatTarget<
  Target extends { readonly environmentId: EnvironmentId; readonly connected: boolean },
>(
  environmentId: EnvironmentId | null,
  targets: ReadonlyArray<Target>,
  catalogIds: Iterable<EnvironmentId>,
): Target | null {
  const targetById = new Map(targets.map((entry) => [entry.environmentId, entry]));
  const defaultTargets = [...catalogIds].flatMap((id) => targetById.get(id) ?? []);
  return (
    (environmentId !== null ? targetById.get(environmentId) : undefined) ??
    defaultTargets.find((entry) => entry.connected) ??
    defaultTargets[0] ??
    null
  );
}

/** Where a new thread opens when the user named `project` but not a machine. */
export function readNewThreadProject(project: EnvironmentProject): EnvironmentProject {
  const configs = appAtomRegistry.get(environmentServerConfigsAtom);
  const connectedIds = appAtomRegistry.get(connectedEnvironmentIdsAtom);
  const operateScopes = appAtomRegistry.get(environmentOperateScopesAtom);
  return resolveNewThreadProject({
    project,
    projects: appAtomRegistry.get(environmentProjects.projectsAtom),
    settings: {
      sidebarProjectGroupingMode: readPreferences().projectGroupingMode,
      sidebarProjectGroupingOverrides: {},
    },
    hasReadyProvider: ({ environmentId, id }) =>
      projectHasReadyProvider(
        connectedIds.includes(environmentId) &&
          operateScopes.get(environmentId)?.canOperate === true,
        configs.get(environmentId),
        id,
      ),
  });
}

/**
 * The project a draft without one opens on, from its environment's `projects`: the one with the
 * latest thread, else the first listed. Without `useLastProject`, No project once the environment
 * has created it, else only a sole project.
 */
export function newChatFallbackProject(input: {
  readonly environmentId: EnvironmentId | null;
  readonly projects: ReadonlyArray<EnvironmentProject>;
  readonly scratchRoot: string | null | undefined;
  readonly threads: ReadonlyArray<EnvironmentThreadShell>;
  readonly useLastProject: boolean;
}): EnvironmentProject | null {
  const { environmentId, scratchRoot, threads, useLastProject } = input;
  if (environmentId === null) return null;
  const scratch = input.projects.find((project) => isScratchProject(project, scratchRoot));
  const projects = input.projects.filter((project) => !isScratchProject(project, scratchRoot));
  if (!useLastProject) return scratch ?? (projects.length === 1 ? (projects[0] ?? null) : null);
  const latest = threads
    .filter((thread) => thread.environmentId === environmentId && thread.archivedAt === null)
    .toSorted((left, right) => Date.parse(right.updatedAt) - Date.parse(left.updatedAt))[0];
  return projects.find((project) => project.id === latest?.projectId) ?? projects[0] ?? null;
}

interface NewChatSeed {
  readonly environmentId: EnvironmentId | null;
  readonly projectId: EnvironmentProject["id"] | null;
}

/**
 * `seed` on the machine the draft will show, since text and files are saved under it. Moved to
 * another when the project the draft would open on has no provider.
 */
export function readNewChatSeed(seed: NewChatSeed): NewChatSeed {
  const projects = appAtomRegistry.get(environmentProjects.projectsAtom);
  const environmentId =
    newChatTarget(
      seed.environmentId,
      appAtomRegistry.get(newChatTargetsAtom),
      appAtomRegistry.get(environmentCatalog.catalogValueAtom).entries.keys(),
    )?.environmentId ?? seed.environmentId;
  const shown = {
    environmentId,
    projectId: environmentId === seed.environmentId ? seed.projectId : null,
  };
  const scratchRoot =
    environmentId === null
      ? undefined
      : appAtomRegistry.get(environmentServerConfigsAtom).get(environmentId)?.scratchWorkspaceRoot;
  const project =
    projects.find(
      (entry) => entry.environmentId === environmentId && entry.id === shown.projectId,
    ) ??
    newChatFallbackProject({
      environmentId,
      projects: projects.filter((entry) => entry.environmentId === environmentId),
      scratchRoot,
      threads: appAtomRegistry.get(environmentThreadShells.navigationThreadShellsAtom),
      useLastProject: readPreferences().useLastProjectForNewThreads,
    });
  if (project === null) return shown;
  const target = readNewThreadProject(project);
  return target === project ? shown : { environmentId: target.environmentId, projectId: target.id };
}
