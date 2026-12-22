// Not from workers-rs, whose suite does not cover how containers end. run.sh adds it to their specs.
import { expect, test } from "vitest";
import { mf, mfUrl } from "./mf";

test.runIf(process.env.TEST_CONTAINER_NAME)("containers can be signalled and destroyed", async () => {
  const response = await mf.dispatchFetch(`${mfUrl}container/lifecycle`);
  expect(await response.json()).toEqual({
    signalled: expect.stringMatching(/exit|137/i),
    runningAfterSignal: false,
    destroyed: expect.stringContaining("no longer needed"),
    runningAfterDestroy: false,
  });
}, 60_000);
