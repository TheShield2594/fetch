import { useLayoutEffect, useRef, useState } from "react";

/**
 * The rendered width of the element the returned ref is on, kept up to date
 * as it resizes; `fallback` until it has been measured (and where nothing is
 * laid out, as in tests). The TV previews scale the TV's dp sizes by it.
 */
export function useBoxWidth<T extends HTMLElement>(fallback: number) {
  const ref = useRef<T>(null);
  const [width, setWidth] = useState(fallback);

  useLayoutEffect(() => {
    const element = ref.current;
    if (!element) return;
    const measure = () => {
      const measured = element.getBoundingClientRect().width;
      if (measured > 0) setWidth(measured);
    };
    measure();
    if (typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  return [ref, width] as const;
}
