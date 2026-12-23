import { type RefObject, useLayoutEffect, useRef } from "react";
import { AnimationCurve, type ViewRef } from "nitro-ui-renderer";

import { useScreenSize } from "../features/thread/embedWidth.ts";
import { useComposeButtonRow, useFloatingBottom } from "./bottomInsets.ts";
import { useSafeArea } from "./safeArea.ts";

export const NOTICE_GUTTER = 16;
const NOTICE_GAP = 12;
export const NOTICE_HEIGHT = 40;
/** Between stacked notices, and beside the compose button. */
const NOTICE_SPACING = 8;
/** From one stacked notice to the next. */
export const NOTICE_STEP = NOTICE_HEIGHT + NOTICE_SPACING;
const ENTER_SECONDS = 0.2;
const LEAVE_SECONDS = 0.1;

export interface NoticeRow {
  readonly bottom: number;
  /** Where the notice's card rests once opened over the compose button. */
  readonly cardBottom: number;
  /** Where a notice is laid out, before `centeredOffset` moves it. */
  readonly left: number;
  readonly maxWidth: number;
  /** Moves a notice this wide to the screen's center, or as near as the compose button lets it. */
  readonly centeredOffset: (width: number) => number;
  readonly besideCompose: boolean;
  /** How far above the screen's bottom a list must end to scroll clear of the notice. */
  readonly clearance: number;
}

/** Where Home's notices go: pills level with the compose button, or where it would be. */
export function useNoticeRow(): NoticeRow {
  const compose = useComposeButtonRow();
  const floatingBottom = useFloatingBottom(NOTICE_GAP);
  const insets = useSafeArea("left", "right");
  const screen = useScreenSize();
  const cardBottom = compose?.bottom ?? floatingBottom;
  const bottom =
    compose === undefined ? floatingBottom : cardBottom + (compose.height - NOTICE_HEIGHT) / 2;
  const left = insets.left + NOTICE_GUTTER;
  const end = compose === undefined ? NOTICE_GUTTER : compose.end + NOTICE_SPACING;
  const maxWidth = Math.max(0, screen.width - insets.right - end - left);
  const fullWidth = screen.width - insets.right - NOTICE_GUTTER - left;
  return {
    bottom,
    cardBottom,
    left,
    maxWidth,
    centeredOffset: (width) => Math.max(0, Math.min((fullWidth - width) / 2, maxWidth - width)),
    besideCompose: compose !== undefined,
    clearance: bottom + NOTICE_STEP,
  };
}

/** The ref for a notice that fades and grows in when it mounts. */
export function useNoticeEntrance(): RefObject<ViewRef | null> {
  const notice = useRef<ViewRef | null>(null);
  useLayoutEffect(() => {
    const view = notice.current;
    if (view === null) return;
    view.opacity = 0;
    view.setScale(0.9, 0.9, 1);
    view.animate(ENTER_SECONDS, AnimationCurve.EaseOut, () => showNotice(view)).startAnimation();
  }, []);
  return notice;
}

export function showNotice(view: ViewRef): void {
  view.opacity = 1;
  view.setScale(1, 1, 1);
}

/** Fades a notice out, then calls `onGone`. */
export function dismissNotice(
  view: ViewRef | null,
  onGone: () => void,
): ReturnType<typeof setTimeout> {
  view
    ?.animate(LEAVE_SECONDS, AnimationCurve.EaseIn, () => {
      view.opacity = 0;
      view.setScale(0.95, 0.95, 1);
    })
    .startAnimation();
  return setTimeout(onGone, LEAVE_SECONDS * 1000);
}
