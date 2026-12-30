// oxlint-disable t3code/no-untranslated-copy -- Personal build only; keeps upstream's catalogs untouched.
import { isNewerVersion } from "@t3tools/client-runtime/app-store";
import { formatBytes } from "@t3tools/shared/formatBytes";
import * as Schema from "effect/Schema";
import * as Atom from "effect/reactivity/Atom";

import { t3Platform } from "../../platform/native.ts";
import { appAtomRegistry } from "../../state/registry.ts";
import { confirmAlert, showAlert } from "../../ui/uikit.ts";

// Personal build only: in-app updates from the fork's releases (see NitroPlusUpdater.kt).

const RELEASES = "https://github.com/RVZO6/t3code/releases";

const Download = Schema.Struct({ name: Schema.String, size: Schema.Number, sha256: Schema.String });
const Manifest = Schema.Struct({
  version: Schema.String,
  apk: Download,
  patches: Schema.Array(
    Schema.Struct({ ...Download.fields, from: Schema.String, fromSha256: Schema.String }),
  ),
});
type Manifest = typeof Manifest.Type;
const decodeManifest = Schema.decodeUnknownSync(Manifest);

let latest: Manifest | null = null;
let busy = false;

/** What the update notice says instead of its usual text, or null. */
export const nitroPlusUpdateLabelAtom = Atom.make<string | null>(null).pipe(
  Atom.keepAlive,
  Atom.withLabel("nitro:nitro-plus-update"),
);
const setLabel = (label: string | null) => appAtomRegistry.set(nitroPlusUpdateLabelAtom, label);

const patchFor = (manifest: Manifest) =>
  manifest.patches.find((patch) => patch.from === t3Platform().getAppBuild().version);

const offerLabel = (manifest: Manifest) =>
  `Update available · ${formatBytes((patchFor(manifest) ?? manifest.apk).size)}`;

/** The newer release's version, or null. */
export async function readNitroPlusUpdate(): Promise<string | null> {
  const response = await fetch(`${RELEASES}/latest/download/update.json`);
  if (!response.ok) throw new Error(`The update check failed with ${response.status}.`);
  const manifest = decodeManifest(await response.json());
  if (!isNewerVersion(manifest.version, t3Platform().getAppBuild().version)) return null;
  latest = manifest;
  if (!busy) setLabel(offerLabel(manifest));
  return manifest.version;
}

async function run(manifest: Manifest, small: boolean): Promise<void> {
  const patch = small ? patchFor(manifest) : undefined;
  const { apk } = manifest;
  if (patch === undefined) {
    const confirmed = await confirmAlert({
      title: "Download the whole app?",
      message: `There is no small update from your version, so this one is ${formatBytes(apk.size)}.`,
      confirmTitle: "Download",
    });
    if (!confirmed) return;
  }
  const download = patch ?? apk;
  setLabel("Starting update…");
  const result = await t3Platform().installNitroPlusUpdate(
    JSON.stringify({
      url: `${RELEASES}/download/${manifest.version}/${download.name}`,
      size: download.size,
      sha256: download.sha256,
      ...(patch === undefined ? {} : { fromSha256: patch.fromSha256 }),
      apkSize: apk.size,
      apkSha256: apk.sha256,
    }),
    (fraction) =>
      setLabel(
        fraction < 1 ? `Downloading ${Math.floor(fraction * 100)}%` : "Installing, app will close…",
      ),
  );
  if (result === "otherBase") await run(manifest, false);
}

export async function installNitroPlusUpdate(): Promise<void> {
  if (latest === null || busy) return;
  const manifest = latest;
  busy = true;
  try {
    await run(manifest, true);
  } catch (error) {
    const reason = String(error instanceof Error ? error.message : error).replace(/^[\w.]+: /, "");
    void showAlert(
      "Couldn't update",
      `${reason}\n\nTap the update again to continue. What was already downloaded is kept.`,
    );
  } finally {
    busy = false;
    setLabel(offerLabel(manifest));
  }
}
