import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { jsonResponse } from "../test/http";
import { getPack, getPacks } from "./packs";

describe("the catalogue read API", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, {})));
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  test("the list has no query, a pack's page carries its id, encoded", async () => {
    await getPacks();
    await getPack("docs.v1");
    await getPack("a/b c");

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(["/api/v1/packs", "/api/v1/packs/docs.v1", "/api/v1/packs/a%2Fb%20c"]);
  });
});
