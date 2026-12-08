import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { jsonResponse } from "../test/http";
import { getOverview, getTrend } from "./overview";

describe("the overview read API", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, {})));
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  test("the overview has no query, a pair's trend carries the pair and the page in it, encoded", async () => {
    await getOverview();
    await getTrend("https://github.com/acme/odd name", "docs.v1", 2, 100);

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([
      "/api/v1/overview",
      "/api/v1/trend?repo=https%3A%2F%2Fgithub.com%2Facme%2Fodd+name&pack=docs.v1&page=2&pageSize=100",
    ]);
  });
});
