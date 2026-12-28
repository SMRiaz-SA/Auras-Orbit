import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const testDir = path.dirname(fileURLToPath(import.meta.url));
const playerJs = readFileSync(path.resolve(
    testDir, '../../main/resources/player-ui/player.js',
), 'utf8');

function loadProductionFunction(name, signature) {
    const source = playerJs.match(new RegExp(`function ${name}\\(${signature}\\) \\{[\\s\\S]*?\\n    \\}`))?.[0];
    assert.ok(source, `Production function ${name} was not found`);
    return new Function(`${source}; return ${name};`)();
}

const seekPositionFromPointer = loadProductionFunction(
    'seekPositionFromPointer', 'clientX, rect, totalDurationMs',
);
const restoreSeekPointerPreview = loadProductionFunction(
    'restoreSeekPointerPreview', 'snapshot, seekBar, seekFill, timeDisplay, formatTime',
);

test('hover and pointer click map the same timeline coordinate across the full bar', () => {
    const durationMs = (82 * 60 + 50) * 1000;
    const targetMs = (4 * 60 + 42) * 1000;
    const rect = { left: 100, width: 1200 };
    const clientX = rect.left + (targetMs / durationMs) * rect.width;

    assert.equal(Math.round(seekPositionFromPointer(clientX, rect, durationMs)), targetMs);
    assert.equal(Math.round(seekPositionFromPointer(rect.left - 20, rect, durationMs)), 0);
    assert.equal(Math.round(seekPositionFromPointer(rect.left + rect.width + 20, rect, durationMs)), durationMs);

    assert.match(playerJs, /seekWrap\.addEventListener\('pointerdown', e => \{[\s\S]*?e\.preventDefault\(\);[\s\S]*?updateSeekFromPointer\(e\.clientX\);/);
    assert.match(playerJs, /seekWrap\.addEventListener\('pointerup', e => \{[\s\S]*?const targetMs = updateSeekFromPointer\(e\.clientX\);[\s\S]*?commitSeekPosition\(targetMs\);/);
    assert.match(playerJs, /const hoverTimeMs = seekPositionFromPointer\(e\.clientX, rect, durationMs\);/);
});

test('pointer cancel restores the committed seek preview without committing the drag target', () => {
    const durationMs = (82 * 60 + 50) * 1000;
    const committedPositionMs = (4 * 60 + 42) * 1000;
    const seekBar = { value: 950 };
    const seekFill = { style: { width: '95%' } };
    const timeDisplay = { innerText: '1:18:40 / 1:22:50' };
    const formatTime = milliseconds => `${Math.round(milliseconds / 1000)}s`;

    const restoredPositionMs = restoreSeekPointerPreview(
        { positionMs: committedPositionMs, durationMs }, seekBar, seekFill, timeDisplay, formatTime,
    );
    const expectedPercent = (committedPositionMs / durationMs) * 100;

    assert.equal(restoredPositionMs, committedPositionMs);
    assert.equal(seekBar.value, expectedPercent * 10);
    assert.equal(seekFill.style.width, `${expectedPercent}%`);
    assert.equal(timeDisplay.innerText, `${committedPositionMs / 1000}s / ${durationMs / 1000}s`);

    assert.match(playerJs, /activeSeekStartState = \{ positionMs: currentPosMs, durationMs \};/);
    assert.match(playerJs, /currentPosMs = restoreSeekPointerPreview\(activeSeekStartState, seekBar, seekFill, timeDisplay, fmt\);/);
    assert.match(playerJs, /seekWrap\.addEventListener\('pointercancel', e => cancelActiveSeekPointer\(e\.pointerId\)\);/);
    assert.match(playerJs, /seekWrap\.addEventListener\('lostpointercapture', e => cancelActiveSeekPointer\(e\.pointerId\)\);/);

    const cancelStart = playerJs.indexOf('const cancelActiveSeekPointer = pointerId => {');
    const cancelEnd = playerJs.indexOf('\n    };', cancelStart);
    assert.ok(cancelStart >= 0 && cancelEnd > cancelStart, 'The production pointer cancel handler was not found');
    assert.doesNotMatch(playerJs.slice(cancelStart, cancelEnd), /send\('seekTo'/);
});
