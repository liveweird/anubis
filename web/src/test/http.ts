// Shared test helper: a JSON Response for fetch mocks (previously copy-pasted per test file).
export function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

/** A fetch answer by exact URL: what `table` holds, else a 404 problem (a call the test did not expect is visible as one). */
export function answerBy(table: Record<string, () => Response | Promise<Response>>) {
  return (url: string): Promise<Response> => {
    const answer = table[url];
    return Promise.resolve(answer ? answer() : jsonResponse(404, { type: "about:blank", title: "Not found", status: 404, detail: "x", instance: url }));
  };
}
