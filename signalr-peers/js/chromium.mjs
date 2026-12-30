// The Scala.js client of this port in a page of Chromium.
//
// Arguments: <time limit in milliseconds> <hub URL> <short hub URL> <peer> <run key> <scenario>...
// The hub program serves the page and the linked client, so the page has the origin of the hub.
// The page writes each result line and at last `exit <code>` to its console. This program copies
// the lines to its standard output and ends with that code. It ends with 1, and says why on its
// standard error, when the page fails or does not end within the time limit.
import { chromium } from "playwright";

const [limitText, ...clientArguments] = process.argv.slice(2);
const limit = Number(limitText);
if (!Number.isFinite(limit) || limit <= 0 || clientArguments.length < 4) {
  console.error("Usage: chromium.mjs <milliseconds> <hub URL> <short hub URL> <peer> <run key> <scenario>...");
  process.exit(2);
}

const origin = new URL(clientArguments[0]).origin;
const fragment = encodeURIComponent(JSON.stringify(clientArguments));

// The run has one end. `finish` settles it one time, with the first code and reason that came,
// and nothing after it changes the result.
let finish;
const finished = new Promise((resolve) => {
  finish = (code, reason) => resolve({ code, reason });
});

// The limit counts from the start of this program, so a slow start of the browser uses it too.
const timer = setTimeout(() => finish(1, `The page wrote no exit line within ${limit} milliseconds.`), limit);

let browser = null;
// The page is set up beside the wait for the end, so the limit also ends a setup that hangs.
const setup = async () => {
  browser = await chromium.launch();
  browser.on("disconnected", () => finish(1, "The browser ended before the page did."));
  const page = await browser.newPage();
  // The listeners are there before the page loads, so no line is lost.
  page.on("console", (message) => {
    const text = message.text();
    const exit = /^exit (\d+)$/.exec(text);
    if (exit) finish(Number(exit[1]));
    else process.stdout.write(text + "\n");
  });
  page.on("pageerror", (error) => finish(1, `The page threw ${error.name}.`));
  page.on("crash", () => finish(1, "The page crashed."));
  page.on("requestfailed", (request) => {
    if (new URL(request.url()).pathname === "/main.js") finish(1, "The page could not load the linked client.");
  });
  page.on("response", (response) => {
    if (new URL(response.url()).pathname === "/main.js" && !response.ok()) {
      finish(1, `The hub program gave the status ${response.status()} for the linked client.`);
    }
  });
  // The page can write its exit line before this call returns, which is fine: the end is settled.
  const response = await page.goto(`${origin}/client.html#${fragment}`);
  if (!response || !response.ok()) finish(1, "The hub program did not serve the page.");
};
setup().catch((error) => finish(1, `The browser failed with ${error.name}.`));

const { code, reason } = await finished;
clearTimeout(timer);
if (reason) console.error(reason);
// A browser that does not close in five seconds is left to the runner, which ends the process tree.
if (browser) {
  await Promise.race([
    browser.close().catch(() => {}),
    new Promise((resolve) => setTimeout(resolve, 5000).unref()),
  ]);
}
process.exitCode = code;
