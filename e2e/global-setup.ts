import { startStack, stopStack } from "./stack.ts";

/**
 * Starts the suite's own stack (stack.ts) and returns the teardown that removes it. A failed start removes what it made before the
 * error reaches Playwright, which runs no teardown for a setup that threw.
 */
export default async function globalSetup(): Promise<() => void> {
  try {
    await startStack();
  } catch (error) {
    stopStack();
    throw error;
  }
  console.log("[e2e] the stack is up; it is removed when the run ends.");
  return stopStack;
}
