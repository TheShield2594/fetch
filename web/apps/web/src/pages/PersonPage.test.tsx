import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from "react-router";
import type { PersonDetail, SearchResult } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { CastSection } from "../components/media-detail/CastSection";
import { TitlePanelProvider } from "../components/media-detail/titlePanel";
import { PersonPage, isLongBiography, splitCredits } from "./PersonPage";

// The person page (#1301): reached from a cast member in the title panel, and
// left by Back to the same panel.

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getPerson: vi.fn(),
      getWatchedTitles: vi.fn(),
      getLists: vi.fn(async () => ({ lists: [] })),
      getAllListItems: vi.fn(async () => ({ items: [] })),
      addToList: vi.fn(),
    },
  };
});

// The panel draws the cast it was given, and nothing else.
vi.mock("../components/MediaDetailPanel", async () => {
  const { useState } = await import("react");
  return {
    DetailPanel: ({ item }: { item: SearchResult }) => (
      <div data-testid="panel">
        <p>Panel: {item.name}</p>
        <CastSection cast={[{ id: 31, name: "Tom Hanks", character: "Forrest", photo: null }]} loading={false} />
      </div>
    ),
    useDetailPanel: () => {
      const [selectedItem, setSelectedItem] = useState<SearchResult | null>(null);
      return {
        selectedItem,
        setSelectedItem,
        panelHistory: [],
        setPanelHistory: () => {},
        panelHistoryLoading: false,
        detail: null,
        detailLoading: false,
      };
    },
  };
});

const { api } = await import("../api");

const person: PersonDetail = {
  id: 31,
  name: "Tom Hanks",
  photo: null,
  biography: "An actor.",
  birthday: "1956-07-09",
  deathday: null,
  knownForDepartment: "Acting",
  films: [
    { imdbId: "tt-forrest", type: "movie", name: "Forrest Gump", year: 1994, poster: null, character: "Forrest", job: null },
    { imdbId: "tt-larry", type: "movie", name: "Larry Crowne", year: 2011, poster: null, character: "Larry", job: "Director, Writer" },
    { imdbId: "tt-things", type: "movie", name: "That Thing You Do!", year: 1996, poster: null, character: null, job: "Director" },
  ],
  shows: [
    { imdbId: "tt-band", type: "series", name: "Band of Brothers", year: 2001, poster: null, character: null, job: "Writer" },
  ],
};

function Url() {
  const location = useLocation();
  const navigate = useNavigate();
  return (
    <>
      <p data-testid="url">{location.pathname + location.search}</p>
      <button type="button" onClick={() => void navigate(-1)}>back</button>
    </>
  );
}

function renderAt(...entries: string[]) {
  return render(
    <MemoryRouter initialEntries={entries} initialIndex={entries.length - 1}>
      <ToastProvider>
        <TitlePanelProvider pageTitle="Fetch" appName="Fetch">
          <Url />
          <Routes>
            <Route path="/person/:tmdbId" element={<PersonPage />} />
            <Route path="*" element={<p>Some page</p>} />
          </Routes>
        </TitlePanelProvider>
      </ToastProvider>
    </MemoryRouter>
  );
}

const url = () => screen.getByTestId("url").textContent;

beforeEach(() => {
  resetDataCacheForTests();
  vi.mocked(api.getPerson).mockReset().mockResolvedValue({ person });
  vi.mocked(api.getWatchedTitles).mockReset().mockResolvedValue({ movies: ["tt-forrest"], series: [] });
});

describe("cast tiles", () => {
  it("link a member with an id to their page, and leave one without as it is", () => {
    render(
      <MemoryRouter>
        <CastSection
          cast={[
            { id: 31, name: "Tom Hanks", character: "Forrest", photo: null },
            { name: "Uncached Person", character: "Someone", photo: null },
          ]}
          loading={false}
        />
      </MemoryRouter>
    );
    expect(screen.getByRole("link", { name: /Tom Hanks/ })).toHaveAttribute("href", "/person/31");
    expect(screen.queryByRole("link", { name: /Uncached Person/ })).toBeNull();
    expect(screen.getByText("Uncached Person")).toBeInTheDocument();
  });
});

describe("splitCredits", () => {
  it("puts cast roles under acting and director credits under directing, newest first", () => {
    const { acting, directing } = splitCredits(person);
    expect(acting.map((c) => c.name)).toEqual(["Larry Crowne", "Forrest Gump"]);
    expect(directing.map((c) => c.name)).toEqual(["Larry Crowne", "That Thing You Do!"]);
  });

  it("keeps a cast credit with no character name under acting when they also directed it", () => {
    const { acting, directing } = splitCredits({
      films: [{ imdbId: "tt-cameo", type: "movie", name: "Cameo", year: 2000, poster: null, character: null, job: "Director", acted: true }],
      shows: [{ imdbId: "tt-made", type: "series", name: "Made", year: 2001, poster: null, character: null, job: "Director", acted: false }],
    });
    expect(acting.map((c) => c.name)).toEqual(["Cameo"]);
    expect(directing.map((c) => c.name)).toEqual(["Made", "Cameo"]);
  });
});

describe("isLongBiography", () => {
  it("is long past the length, or past four lines however short", () => {
    expect(isLongBiography("An actor.")).toBe(false);
    expect(isLongBiography("x".repeat(321))).toBe(true);
    expect(isLongBiography("One\nTwo\nThree\nFour")).toBe(false);
    expect(isLongBiography("One\nTwo\nThree\nFour\nFive")).toBe(true);
  });
});

describe("PersonPage", () => {
  it("shows acting and directing in separate sections, with the profile's watched ticks", async () => {
    renderAt("/person/31");

    expect(await screen.findByRole("heading", { level: 1, name: "Tom Hanks" })).toBeInTheDocument();
    const acting = screen.getByRole("heading", { name: "Acting" }).closest("section")!;
    const directing = screen.getByRole("heading", { name: "Directing" }).closest("section")!;
    expect(within(acting).getByText("Forrest Gump")).toBeInTheDocument();
    expect(within(acting).queryByText("That Thing You Do!")).toBeNull();
    expect(within(directing).getByText("That Thing You Do!")).toBeInTheDocument();
    expect(within(directing).queryByText("Forrest Gump")).toBeNull();
    // The writer-only show is in neither.
    expect(screen.queryByText("Band of Brothers")).toBeNull();

    // Forrest Gump is watched: its card carries the tick Discover's does.
    expect(await within(acting).findByText("Watched")).toBeInTheDocument();
    expect(api.getPerson).toHaveBeenCalledWith(31, expect.anything());
  });

  it("renders not found for an id that isn't a number", () => {
    renderAt("/person/abc");
    expect(screen.getByRole("heading", { name: "Page not found" })).toBeInTheDocument();
    expect(api.getPerson).not.toHaveBeenCalled();
  });

  it("offers Retry when the person can't be loaded", async () => {
    const user = userEvent.setup();
    vi.mocked(api.getPerson).mockRejectedValueOnce(new Error("network down"));
    renderAt("/person/31");

    await user.click(await screen.findByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("heading", { level: 1, name: "Tom Hanks" })).toBeInTheDocument();
  });

  it("opens a title over the page, and Back from the page returns to the panel it came from", async () => {
    const user = userEvent.setup();
    renderAt("/discover?title=movie%3Att-cast");
    expect(screen.getByText("Panel: tt-cast")).toBeInTheDocument();

    await user.click(screen.getByRole("link", { name: /Tom Hanks/ }));
    expect(url()).toBe("/person/31");
    expect(screen.queryByTestId("panel")).toBeNull();

    // A title on the person page opens the panel over it.
    await user.click(await screen.findByRole("button", { name: "Open details for Forrest Gump" }));
    expect(url()).toBe("/person/31?title=movie%3Att-forrest");
    await user.click(screen.getByRole("button", { name: "back" }));
    expect(url()).toBe("/person/31");

    await user.click(screen.getByRole("button", { name: "back" }));
    expect(url()).toBe("/discover?title=movie%3Att-cast");
    expect(screen.getByText("Panel: tt-cast")).toBeInTheDocument();
  });
});
