import { Android, iOS } from "nitro-core";
import type { View } from "nitro-ui-renderer/hybrids";

export * from "#nitro/ActivityIndicatorView";

/** The platform's indeterminate spinner, animating while on screen. */
@iOS({ language: "swift", implementation: { className: "HybridActivityIndicatorView" } })
@Android({ language: "kotlin", implementation: { className: "HybridActivityIndicatorView" } })
export declare class ActivityIndicatorView extends View {
  public constructor();
  /** CSS color of the spinner; "" is the platform's muted tint. */
  color: string;
}
