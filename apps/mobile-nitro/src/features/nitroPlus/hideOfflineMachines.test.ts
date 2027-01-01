import { EnvironmentId } from "@t3tools/contracts/baseSchemas";
import { expect, it } from "vite-plus/test";

import {
  HIDE_OFFLINE_DELAY_MS,
  NO_OFFLINE_MACHINES,
  stepOfflineMachines,
} from "./hideOfflineMachines.logic.ts";

const laptop = EnvironmentId.make("laptop");
type Phase = Parameters<typeof stepOfflineMachines>[1][number]["connectionState"];

function run(
  steps: ReadonlyArray<{ at: number; laptop: Phase; server?: Phase; appOpen?: boolean }>,
) {
  let state = NO_OFFLINE_MACHINES;
  for (const step of steps) {
    state = stepOfflineMachines(
      state,
      [
        { environmentId: laptop, isEnabled: true, connectionState: step.laptop },
        {
          environmentId: EnvironmentId.make("server"),
          isEnabled: true,
          connectionState: step.server ?? "connected",
        },
      ],
      step.at,
      step.appOpen ?? true,
    );
  }
  return state.hidden.has(laptop);
}
const LATER = HIDE_OFFLINE_DELAY_MS;

it("hides a machine only after the delay, until it connects", () => {
  expect(run([{ at: 0, laptop: "reconnecting" }])).toBe(false);
  const offline = [
    { at: 0, laptop: "reconnecting" },
    { at: LATER - 1, laptop: "connecting" },
    { at: LATER, laptop: "reconnecting" },
  ] as const;
  expect(run(offline.slice(0, 2))).toBe(false);
  expect(run(offline)).toBe(true);
  expect(run([...offline, { at: LATER + 1, laptop: "connecting", appOpen: false }])).toBe(true);
  expect(run([...offline, { at: LATER + 1, laptop: "connected" }])).toBe(false);
  expect(run([...offline, { at: LATER + 1, laptop: "error" }])).toBe(false);
});

it("does not count time without a network or in the background", () => {
  expect(
    run([
      { at: 0, laptop: "reconnecting", server: "reconnecting" },
      { at: LATER, laptop: "reconnecting", server: "reconnecting" },
      { at: LATER + 1, laptop: "reconnecting" },
    ]),
  ).toBe(false);
  expect(
    run([
      { at: 0, laptop: "reconnecting" },
      { at: 1, laptop: "reconnecting", appOpen: false },
      { at: LATER * 9, laptop: "reconnecting" },
    ]),
  ).toBe(false);
});
