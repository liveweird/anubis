import { describe, expect, it, test } from "vitest"
import { title } from "./main"

describe("the title", () => {
  it("names the service", () => {
    expect(title).toBe("kotlin-service")
  })

  it.each(["kotlin", "service"])("holds %s", (part) => {
    expect(title).toContain(part)
  })

  // it("in a comment") declares nothing, and neither does "test(in a string)".
  test("is not empty", () => {
    expect(title.length).toBeGreaterThan(0)
  })
})
