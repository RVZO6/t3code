// oxlint-disable t3code/no-untranslated-copy -- Personal build only; keeps upstream's catalogs untouched.
import { Platform } from "nitro-ui-core";
import { useEffect, useState } from "react";

import { onAppStateChange } from "../../platform/deviceSignals.ts";
import { t3Platform } from "../../platform/native.ts";
import { GroupedSection } from "../../ui/Grouped.tsx";
import { showAlert } from "../../ui/uikit.ts";
import { requestNotificationPermission } from "../notifications/pushRegistration.ts";
import { ActionRow, Note, ToggleRow } from "./controls.tsx";

function openAccessSettings(): void {
  if (!t3Platform().openOfficialNotificationAccessSettings()) {
    void showAlert(
      "Couldn't open Settings",
      "Open Android Settings, search for Notification access, then allow T3 Nitro+.",
    );
  }
}

/**
 * Personal, temporary workaround (see OfficialNotificationRelay.kt). Delete it once this app can
 * receive its own notifications.
 */
export function OfficialNotificationsSection() {
  return Platform.OS === "android" ? <AndroidSection /> : null;
}

function AndroidSection() {
  const [state, setState] = useState(() => t3Platform().officialNotificationRelayState());
  const [permitted, setPermitted] = useState(true);

  useEffect(
    () =>
      onAppStateChange((appState) => {
        if (appState === "active") setState(t3Platform().officialNotificationRelayState());
      }),
    [],
  );

  const onChange = async (enabled: boolean) => {
    if (enabled) {
      const permission = await requestNotificationPermission().catch(() => "denied" as const);
      setPermitted(permission === "granted");
      if (permission !== "granted") return;
    }
    t3Platform().setOfficialNotificationRelay(enabled);
    const next = t3Platform().officialNotificationRelayState();
    setState(next);
    if (next === "needsAccess") openAccessSettings();
  };

  return (
    <>
      <GroupedSection title="Temporary workaround">
        <ToggleRow
          title="Open official app alerts here"
          description="Replaces the official T3 Code app's alerts with copies that open in Nitro+"
          value={state !== "off"}
          onChange={(value) => void onChange(value)}
        />
        {state === "needsAccess" ? (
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
      {state === "needsAccess" ? (
        <Note>
          Not working yet: Android needs your permission. If the switch there is blocked, open
          Nitro+'s App info, tap the menu at the top right, then Allow restricted settings.
        </Note>
      ) : null}
      <Note>
        Not a T3 Code feature. This stopgap exists only in this build, until Nitro+ can receive its
        own notifications, and will then be removed. Keep the official app installed, signed in to
        T3 Connect and with its notifications on. Android's permission covers every app, but only T3
        Code's alerts are used.
      </Note>
    </>
  );
}
