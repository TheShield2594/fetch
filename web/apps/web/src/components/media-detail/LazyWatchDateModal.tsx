import { lazy, Suspense, type ComponentProps } from "react";

const Modal = lazy(() => import("./WatchDateModal").then((m) => ({ default: m.WatchDateModal })));

/**
 * The "When did you watch it?" dialog, fetched the first time it opens: it is
 * never on screen at load, so it stays off the cold start.
 */
export function WatchDateModal(props: ComponentProps<typeof Modal>) {
  return (
    <Suspense fallback={null}>
      <Modal {...props} />
    </Suspense>
  );
}
