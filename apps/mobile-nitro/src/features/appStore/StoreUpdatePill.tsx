import { useAtomValue } from "@effect/atom-react";
import { msg } from "gt-i18n";
import { useLayoutEffect, useRef } from "react";
import { Text, View } from "nitro-ui-renderer";

import { useMessages } from "../../i18n/messages.ts";
import { preferencesAtom, savePreferences } from "../../state/preferences.ts";
import { Icon } from "../../ui/Icon.tsx";
import {
  dismissNotice,
  NOTICE_HEIGHT,
  NOTICE_STEP,
  type NoticeRow,
  useNoticeEntrance,
} from "../../ui/noticeRow.ts";
import { Pressable } from "../../ui/Pressable.tsx";
import { useTheme } from "../../ui/theme.ts";
import { nitroPlusUpdateLabelAtom } from "./nitroPlusUpdate.ts";
import { openStorePage, storeUpdateAtom } from "./storeUpdate.ts";

/** The store release to offer, or null once the user has closed its notice. */
export function useOfferedStoreUpdate(): string | null {
  const update = useAtomValue(storeUpdateAtom);
  const dismissed = useAtomValue(preferencesAtom, (prefs) => prefs.dismissedStoreUpdate);
  return update === dismissed ? null : update;
}

const MOVE_SECONDS = 0.18;

/** Tapping it opens the store. It is `raised` above HostPressurePill while that shows. */
export function StoreUpdatePill(props: {
  readonly update: string;
  readonly row: NoticeRow;
  readonly raised: boolean;
}) {
  const { row, raised } = props;
  const theme = useTheme();
  const m = useMessages();
  const nitroPlusLabel = useAtomValue(nitroPlusUpdateLabelAtom);
  const pillRef = useNoticeEntrance();
  const placed = useRef(false);
  const height = NOTICE_HEIGHT - 2;

  useLayoutEffect(() => {
    const pill = pillRef.current;
    if (pill === null) return;
    const move = () => pill.setTranslation(pill.translation.x, raised ? -NOTICE_STEP : 0, 0);
    if (!placed.current) {
      placed.current = true;
      move();
      return;
    }
    const moving = pill.animateSpring(MOVE_SECONDS, 1, move);
    moving.startAnimation();
    return () => moving.stopAnimation(true);
  }, [raised, pillRef]);

  // Runs on every render, since a translated label or a rotation changes the pill's place.
  useLayoutEffect(() => {
    const pill = pillRef.current;
    if (pill === null) return;
    pill.setTranslation(row.centeredOffset(pill.getFrame().width), pill.translation.y, 0);
  });

  return (
    <View
      ref={pillRef}
      layout={{
        position: "absolute",
        left: row.left,
        bottom: row.bottom,
        maxWidth: row.maxWidth,
        flexDirection: "row",
        borderWidth: 1,
        overflow: "hidden",
      }}
      style={{
        background: theme.cardAlt,
        borderColor: theme.border,
        cornerRadius: NOTICE_HEIGHT / 2,
      }}
    >
      <Pressable
        onPress={openStorePage}
        layout={{
          flexShrink: 1,
          minWidth: 0,
          height,
          flexDirection: "row",
          alignItems: "center",
          gap: 6,
          paddingLeft: 12,
        }}
      >
        <Icon name="arrow.down.circle" size={16} color={theme.icon} />
        <Text
          fontSize={13}
          fontWeight="medium"
          color={theme.foreground}
          numberOfLines={1}
          iosRenderer="label"
          layout={{ flexShrink: 1, minWidth: 0 }}
        >
          {nitroPlusLabel ?? m(msg("Update available"))}
        </Text>
      </Pressable>
      <Pressable
        accessibilityTitle={m(msg("Dismiss"))}
        onPress={() =>
          dismissNotice(
            pillRef.current,
            () => void savePreferences({ dismissedStoreUpdate: props.update }),
          )
        }
        layout={{ width: 38, height, alignItems: "center", justifyContent: "center" }}
      >
        <Icon name="xmark" size={12} color={theme.muted} />
      </Pressable>
    </View>
  );
}
