import { render, screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { WatchProviders } from "../../api";
import { ProvidersSection } from "./ProvidersSection";

const provider = (id: number, name: string) => ({ id, name, logo: null });
const EMPTY: WatchProviders = { link: null, flatrate: [], free: [], ads: [], rent: [], buy: [], region: "GB" };

describe("ProvidersSection (#1114)", () => {
  it("groups every tier, names the region and links out in a new tab", () => {
    render(
      <ProvidersSection
        loading={false}
        providers={{
          link: "https://www.themoviedb.org/movie/1/watch?locale=GB",
          flatrate: [provider(8, "Netflix")],
          free: [provider(9, "BBC iPlayer")],
          ads: [provider(10, "Pluto TV")],
          rent: [provider(2, "Apple TV")],
          buy: [provider(3, "Google Play Movies")],
          region: "GB",
        }}
      />
    );

    expect(within(screen.getByRole("list", { name: "Stream" })).getByText("Netflix")).toBeInTheDocument();
    const free = screen.getByRole("list", { name: "Free" });
    expect(within(free).getByText("BBC iPlayer")).toBeInTheDocument();
    expect(within(free).getByText("Pluto TV").closest("li")).toHaveTextContent("with ads");
    expect(within(screen.getByRole("list", { name: "Rent" })).getByText("Apple TV")).toBeInTheDocument();
    expect(within(screen.getByRole("list", { name: "Buy" })).getByText("Google Play Movies")).toBeInTheDocument();

    expect(screen.getByTestId("providers-region")).toHaveTextContent(/^in (United Kingdom|GB)$/);
    const link = screen.getByRole("link", { name: /See all on TMDB/ });
    expect(link).toHaveAttribute("href", "https://www.themoviedb.org/movie/1/watch?locale=GB");
    expect(link).toHaveAttribute("target", "_blank");
    expect(link).toHaveAttribute("rel", "noopener noreferrer");
  });

  it("shows a title that is only available with ads, or to rent", () => {
    render(<ProvidersSection loading={false} providers={{ ...EMPTY, rent: [provider(2, "Apple TV")] }} />);

    expect(screen.getByText("Where to Watch")).toBeInTheDocument();
    expect(screen.queryByRole("list", { name: "Stream" })).not.toBeInTheDocument();
    expect(screen.getByRole("list", { name: "Rent" })).toBeInTheDocument();
  });

  it("renders nothing when every tier is empty", () => {
    const { container } = render(<ProvidersSection loading={false} providers={EMPTY} />);
    expect(container).toBeEmptyDOMElement();
  });

  it("reads an older API's answer without rent, buy or region", () => {
    render(
      <ProvidersSection loading={false} providers={{ link: null, flatrate: [provider(8, "Netflix")], free: [], ads: [] }} />
    );

    expect(screen.getByText("Netflix")).toBeInTheDocument();
    expect(screen.queryByTestId("providers-region")).not.toBeInTheDocument();
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
  });
});
