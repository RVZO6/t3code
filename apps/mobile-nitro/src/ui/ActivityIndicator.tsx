import { ActivityIndicatorView } from "app-t3uikit";
import { registerView, type SharedViewProps, viewPropsSetters } from "nitro-ui-renderer";

import { useTheme } from "./theme.ts";

interface NativeActivityIndicatorProps extends SharedViewProps {
  color?: string;
}

declare module "nitro-ui-renderer" {
  interface ViewDefinitionMap {
    ActivityIndicatorView: { view: ActivityIndicatorView; props: NativeActivityIndicatorProps };
  }
}

const NativeActivityIndicator = registerView(
  "ActivityIndicatorView",
  () => new ActivityIndicatorView(),
  {
    ...viewPropsSetters,
    color: (view, value) => {
      view.color = value ?? "";
    },
  },
);

/**
 * apps/mobile's AppActivityIndicator: the platform spinner, muted for a page or card. On a filled
 * control, pass the color its icon would have.
 */
export function ActivityIndicator(
  props: Pick<SharedViewProps, "layout"> & { readonly color?: string },
) {
  const theme = useTheme();
  return (
    <NativeActivityIndicator
      color={props.color ?? theme.muted}
      layout={props.layout ?? { width: 24, height: 24 }}
    />
  );
}
