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
const browser = await chromium.launch();

// One end: the first reason wins, and the browser is closed before the process ends.
let ended = false;
const end = async (code, reason) => {
  if (ended) return;
  ended = true;
  if (reason) console.error(reason);
  await browser.close().catch(() => {});
  process.exitCode = code;
};

const timer = setTimeout(() => end(1, `The page wrote no exit line within ${limit} milliseconds.`), limit);

try {
  const page = await browser.newPage();
  // The listeners are there before the page loads, so no line is lost.
  page.on("console", (message) => {
    const text = message.text();
    const exit = /^exit (\d+)$/.exec(text);
    if (exit) end(Number(exit[1]));
    else process.stdout.write(text + "\n");
  });
  page.on("pageerror", (error) => end(1, `The page threw ${error.name}.`));
  page.on("crash", () => end(1, "The page crashed."));
  page.on("requestfailed", (request) => {
    if (new URL(request.url()).pathname === "/main.js") end(1, "The page could not load the linked client.");
  });
  const response = await page.goto(`${origin}/client.html#${fragment}`);
  if (!response || !response.ok()) await end(1, "The hub program did not serve the page.");
} catch (error) {
  await end(1, `The browser failed with ${error.name}.`);
} finally {
  // The timer holds the process open until the page ended or the limit passed.
  const wait = setInterval(() => {
    if (ended) {
      clearTimeout(timer);
      clearInterval(wait);
    }
  }, 50);
}
