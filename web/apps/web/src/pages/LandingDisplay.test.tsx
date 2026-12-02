import { render } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MosaicCandidate } from "./LandingDisplay";

const SRC = { avif: "/landing/pick.avif", webp: "/landing/pick.webp" };

afterEach(() => vi.restoreAllMocks());

describe("MosaicCandidate", () => {
  it("under reduced motion, takes the mosaic off the winner before the picture is sampled", () => {
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue({} as CanvasRenderingContext2D);
    const { container } = render(<MosaicCandidate src={SRC} winner resolve={false} started={false} reduced />);
    expect(container.querySelector("canvas")).toHaveClass("is-resolved");
    expect(container.querySelector("picture")).toHaveClass("is-shown");
  });

  it("keeps the mosaic over a loser", () => {
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue({} as CanvasRenderingContext2D);
    const { container } = render(<MosaicCandidate src={SRC} winner={false} resolve={false} started={false} reduced />);
    expect(container.querySelector("canvas")).not.toHaveClass("is-resolved");
  });
});
