import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { jsonResponse } from "../test/http";
import { getResult, getResultHistory, getRun, getRuns } from "./runs";

describe("the runs read API", () => {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(200, {})));
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  test("each call asks for its own address", async () => {
    await getRuns(3, 20);
    await getRun("run id/1");
    await getResult(11);
    await getResultHistory(11);

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([
      "/api/v1/runs?page=3&pageSize=20",
      "/api/v1/runs/run%20id%2F1",
      "/api/v1/results/11",
      "/api/v1/results/11/history?limit=100",
    ]);
  });
});
