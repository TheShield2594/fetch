import { act, render, screen } from "@testing-library/react";
import { useEffect } from "react";
import { describe, expect, it } from "vitest";
import { MemoryRouter, useLocation, useNavigate } from "react-router";
import { useHistoryOverlay } from "./useHistoryOverlay";
import { useHistoryParam } from "./useHistoryParam";

type Hooks = {
  overlay: ReturnType<typeof useHistoryOverlay>;
  dayParam: ReturnType<typeof useHistoryParam>;
  navigate: ReturnType<typeof useNavigate>;
};
/** The harness's hooks as of its last render. */
const hooks = {} as Hooks;

function Harness() {
  const overlay = useHistoryOverlay("sheet");
  const dayParam = useHistoryParam("day");
  const navigate = useNavigate();
  useEffect(() => {
    Object.assign(hooks, { overlay, dayParam, navigate });
  });
  const location = useLocation();
  return <output data-testid="where">{location.pathname + location.search}</output>;
}

/** Arrived at `/page` from `/`, so Back past the page leaves it. */
const renderAt = (url = "/page", state?: unknown) =>
  render(
    <MemoryRouter initialEntries={["/", { pathname: url.split("?")[0]!, search: url.includes("?") ? `?${url.split("?")[1]}` : "", state }]} initialIndex={1}>
      <Harness />
    </MemoryRouter>
  );

const where = () => screen.getByTestId("where").textContent;
const back = () => act(() => void hooks.navigate(-1));

describe("useHistoryOverlay", () => {
  it("opens on a pushed entry for the same page, and Back closes it there", () => {
    renderAt();

    act(() => hooks.overlay.open());
    expect(hooks.overlay.isOpen).toBe(true);
    expect(where()).toBe("/page");

    back();
    expect(hooks.overlay.isOpen).toBe(false);
    expect(where()).toBe("/page");
  });

  it("closes by stepping back over its entry, so the next Back leaves the page", () => {
    renderAt();

    act(() => hooks.overlay.open());
    act(() => hooks.overlay.close());
    expect(hooks.overlay.isOpen).toBe(false);

    back();
    expect(where()).toBe("/");
  });

  it("closes an entry it did not push — a reload — in place", () => {
    renderAt("/page", { overlay: "sheet", overlayIds: { sheet: "from-before-the-reload" } });
    expect(hooks.overlay.isOpen).toBe(true);

    act(() => hooks.overlay.close());
    expect(hooks.overlay.isOpen).toBe(false);
    expect(where()).toBe("/page");

    back();
    expect(where()).toBe("/");
  });

  it("leaves another overlay's entry alone", () => {
    renderAt("/page", { overlay: "palette" });

    act(() => hooks.overlay.close());

    expect(where()).toBe("/page");
    back();
    expect(where()).toBe("/");
  });

  it("is closed by a link that replaces its entry, and Back then leaves for the page before", () => {
    renderAt();

    act(() => hooks.overlay.open());
    act(() => void hooks.navigate("/elsewhere", { replace: true }));
    expect(hooks.overlay.isOpen).toBe(false);
    // Nothing to do: the entry is gone already.
    act(() => hooks.overlay.close());
    expect(where()).toBe("/elsewhere");

    back();
    expect(where()).toBe("/page");
    expect(hooks.overlay.isOpen).toBe(false);
  });
});

describe("useHistoryParam", () => {
  it("pushes the parameter, and Back takes it off again", () => {
    renderAt("/calendar?view=month");

    act(() => hooks.dayParam.open("2026-12-03"));
    expect(where()).toBe("/calendar?view=month&day=2026-12-03");
    expect(hooks.dayParam.value).toBe("2026-12-03");

    back();
    expect(where()).toBe("/calendar?view=month");
    expect(hooks.dayParam.value).toBeNull();
  });

  it("closes by stepping back, leaving no entry", () => {
    renderAt("/calendar");

    act(() => hooks.dayParam.open("2026-12-03"));
    act(() => hooks.dayParam.close());
    expect(where()).toBe("/calendar");

    back();
    expect(where()).toBe("/");
  });

  it("opens from the address alone, and closes that in place", () => {
    renderAt("/calendar?day=2026-12-03");
    expect(hooks.dayParam.value).toBe("2026-12-03");

    act(() => hooks.dayParam.close());
    expect(where()).toBe("/calendar");

    back();
    expect(where()).toBe("/");
  });
});
