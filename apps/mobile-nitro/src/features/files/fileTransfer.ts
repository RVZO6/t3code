import type { AssetResource } from "@t3tools/contracts/assets";
import type { EnvironmentId } from "@t3tools/contracts/baseSchemas";
import { msg } from "gt-i18n";
import { Platform } from "nitro-ui-core";

import type { MessageResolver } from "../../i18n/messages.ts";
import { refreshAssetUrl } from "../../state/assets.ts";
import type { MenuItem } from "../../ui/NavigationBar.tsx";
import { alert, downloadFile, shareFileFromUrl } from "../../ui/uikit.ts";

/** Android has a Downloads folder; iOS saves to Files from the share sheet. */
export const CAN_DOWNLOAD_FILES = Platform.OS === "android";

type FileTransfer = "download" | "share";
type UrlSource = () => string | null | Promise<string | null>;

export async function transferFile(
  kind: FileTransfer,
  source: UrlSource,
  name: string,
  resolve: MessageResolver,
): Promise<void> {
  try {
    const url = await source();
    if (url === null) {
      throw new Error(resolve(msg("The file could not be loaded. Reconnect and try again.")));
    }
    if (kind === "download") downloadFile(url, name, resolve(msg`Downloading ${{ name }}`));
    else await shareFileFromUrl(url, name);
  } catch (error: unknown) {
    alert(
      kind === "download"
        ? resolve(msg("Could not download file"))
        : resolve(msg("Could not share file")),
      error instanceof Error ? error.message : resolve(msg("Try again.")),
    );
  }
}

/** Signs a host file of any type; only an attachment download is served for unpreviewable ones. */
export function hostFileSource(
  environmentId: EnvironmentId,
  threadId: Extract<AssetResource, { _tag: "media-file" }>["threadId"],
  path: string,
): UrlSource {
  return () =>
    refreshAssetUrl(environmentId, {
      _tag: "media-file",
      threadId,
      path,
      disposition: "attachment",
    });
}

export function fileTransferMenuItems(
  source: UrlSource,
  name: string,
  resolve: MessageResolver,
): MenuItem[] {
  return [
    ...(CAN_DOWNLOAD_FILES
      ? [
          {
            id: "download",
            title: resolve(msg({ context: "verb" })`Download`),
            icon: "tray.and.arrow.down",
            onPress: () => void transferFile("download", source, name, resolve),
          },
        ]
      : []),
    {
      id: "share",
      title: resolve(msg("Save or share")),
      icon: "square.and.arrow.up",
      onPress: () => void transferFile("share", source, name, resolve),
    },
  ];
}
