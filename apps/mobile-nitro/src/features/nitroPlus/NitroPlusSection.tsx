// oxlint-disable t3code/no-untranslated-copy -- Personal build only; keeps upstream's catalogs untouched.
import { useAtomValue } from "@effect/atom-react";
import { Platform } from "nitro-ui-core";
import { useEffect, useState } from "react";

import type { MessageResolver } from "../../i18n/messages.ts";
import { onAppStateChange } from "../../platform/deviceSignals.ts";
import { t3Platform } from "../../platform/native.ts";
import { preferencesAtom, savePreferences } from "../../state/preferences.ts";
import { GroupedSection } from "../../ui/Grouped.tsx";
import { showAlert } from "../../ui/uikit.ts";
import { requestNotificationPermission } from "../notifications/pushRegistration.ts";
import { ActionRow, Note, ToggleRow } from "../settings/controls.tsx";
import { filterSettingsSections } from "../settings/settingsSearch.ts";

const TITLE = "Nitro+";
const SEARCH_SECTIONS = [
  {
    title: TITLE,
    rows: [
      { id: "offline", title: "Hide offline machines", terms: ["environments", "threads"] },
      { id: "alerts", title: "Open official app alerts here", terms: ["notifications"] },
    ],
  },
];

/** Whether the settings search shows the section. An empty search shows everything. */
export function matchesNitroPlus(query: string, resolve: MessageResolver): boolean {
  return (
    Platform.OS === "android" && filterSettingsSections(SEARCH_SECTIONS, query, resolve).length > 0
  );
}

function openAccessSettings(): void {
  if (!t3Platform().openOfficialNotificationAccessSettings()) {
    void showAlert(
      "Couldn't open Settings",
      "Open Android Settings, search for Notification access, then allow T3 Nitro+.",
    );
  }
}

/**
 * The settings of this personal build that are not meant for upstream, apart from upstream's own.
 * "Open official app alerts here" is a temporary workaround (see OfficialNotificationRelay.kt).
 * Delete it once this app can receive its own notifications.
 */
export function NitroPlusSection() {
  const hideOfflineMachines = useAtomValue(
    preferencesAtom,
    (preferences) => preferences.hideOfflineMachines === true,
  );
  const [relay, setRelay] = useState(() => t3Platform().officialNotificationRelayState());
  const [permitted, setPermitted] = useState(true);

  useEffect(
    () =>
      onAppStateChange((appState) => {
        if (appState === "active") setRelay(t3Platform().officialNotificationRelayState());
      }),
    [],
  );

  const changeRelay = async (enabled: boolean) => {
    if (enabled) {
      const permission = await requestNotificationPermission().catch(() => "denied" as const);
      setPermitted(permission === "granted");
      if (permission !== "granted") return;
    }
    t3Platform().setOfficialNotificationRelay(enabled);
    const next = t3Platform().officialNotificationRelayState();
    setRelay(next);
    if (next === "needsAccess") openAccessSettings();
  };

  return (
    <>
      <GroupedSection title={TITLE}>
        <ToggleRow
          title="Hide offline machines"
          description="Their threads leave Chats after 20 seconds and return when the machine reconnects"
          value={hideOfflineMachines}
          onChange={(value) => void savePreferences({ hideOfflineMachines: value })}
        />
        <ToggleRow
          title="Open official app alerts here"
          description="Temporary. Replaces the official T3 Code app's alerts with copies that open in Nitro+"
          value={relay !== "off"}
          onChange={(value) => void changeRelay(value)}
        />
        {relay === "needsAccess" ? (
          <ActionRow
            icon="exclamationmark.triangle"
            title="Allow notification access"
            onPress={openAccessSettings}
          />
        ) : null}
      </GroupedSection>
      {permitted ? null : (
        <Note tone="danger">
          Allow notifications for Nitro+ in Android Settings first, then turn this on.
        </Note>
      )}
      {relay === "needsAccess" ? (
        <Note>
          Not working yet: Android needs your permission. If the switch there is blocked, open
          Nitro+'s App info, tap the menu at the top right, then Allow restricted settings.
        </Note>
      ) : null}
      {relay === "off" ? null : (
        <Note>
          Keep the official app installed, signed in to T3 Connect and with its notifications on.
          Android's permission covers every app, but only T3 Code's alerts are used.
        </Note>
      )}
    </>
  );
}
