// Structural test (no database): a cancelled / frozen ordinary pending order sends the silent ORDER_UNAVAILABLE
// to every driver who received the order alert, so the outside-app popup closes at once.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { buildLegacyExports } from '../scripts/legacy-exports.js';

test('push-events cancel/freeze branch closes popups of all alerted drivers for ordinary orders', () => {
  buildLegacyExports();
  const src = fs.readFileSync(new URL('../legacy/push-events/main.js.runtime.js', import.meta.url), 'utf8');
  const start = src.indexOf('} else if (frozen || ["cancelled", "canceled", "deleted"].includes(status)) {');
  const end = src.indexOf('} else if (status === "transferred" && Number(document.dispatchRevision || 0) === 1) {');
  assert.ok(start > 0 && end > start, 'cancel branch found');
  const branch = src.slice(start, end);
  assert.match(branch, /Number\(document\.dispatchRevision \|\| 0\) !== 1/);
  assert.match(branch, /!text\(document\.acceptedBy\)\.trim\(\) && !text\(document\.acceptedById\)\.trim\(\)/);
  assert.match(branch, /await loadOrderReceivers\(databases\)/);
  assert.match(branch, /excluded\.has\(text\(u\.userId\)\)/);
  assert.match(branch, /action:"ORDER_UNAVAILABLE"/);
  // the availability push is actually sent before the main alert
  assert.match(src, /delivery\.availability\s*\?\s*await sendPush\(databases, delivery\.availability\.targets/);
});
