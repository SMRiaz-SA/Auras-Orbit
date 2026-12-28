import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const testDir = path.dirname(fileURLToPath(import.meta.url));
const playerUiDir = path.resolve(testDir, '../../main/resources/player-ui');
const html = readFileSync(path.join(playerUiDir, 'player.html'), 'utf8');
const css = readFileSync(path.join(playerUiDir, 'player.css'), 'utf8');
const playerJs = readFileSync(path.join(playerUiDir, 'player.js'), 'utf8');
const composeSource = readFileSync(path.resolve(
    testDir, '../../main/kotlin/com/lagradost/cloudstream3/desktop/player/ComposeNativeWebPlayer.kt',
), 'utf8');

function loadProductionFunction(name, signature) {
    const source = playerJs.match(new RegExp(`function ${name}\\(${signature}\\) \\{[\\s\\S]*?\\n    \\}`))?.[0];
    assert.ok(source, `Production function ${name} was not found`);
    return new Function(`${source}; return ${name};`)();
}

const setProbingOverlayVisible = loadProductionFunction('setProbingOverlayVisible', 'pOverlay, visible');
const isProbingPlaybackReady = loadProductionFunction('isProbingPlaybackReady', 'meta');

function makeOverlay() {
    const classes = new Set();
    const attributes = new Map();
    return {
        classes,
        attributes,
        overlay: {
            classList: {
                toggle(name, enabled) {
                    if (enabled) classes.add(name);
                    else classes.delete(name);
                },
            },
            setAttribute(name, value) { attributes.set(name, value); },
            inert: false,
        },
    };
}

test('early play and position signals do not hide Cancel before readiness', () => {
    const { overlay, classes, attributes } = makeOverlay();
    setProbingOverlayVisible(overlay, true);
    assert.equal(classes.has('active'), true);
    assert.equal(overlay.inert, false);
    assert.equal(attributes.get('aria-hidden'), 'false');

    // The provider can finish probing before MPV reports readiness. That state must
    // leave the loading overlay and Cancel button available while the stream connects.
    const connecting = {
        isProbing: false,
        isPlaybackReady: false,
        isExhausted: false,
        isAudioMode: false,
    };
    const earlySignals = [
        { meta: { ...connecting, isPlaying: true }, positionMs: 0 },
        { meta: connecting, positionMs: 100 },
        { meta: { ...connecting, isAudioMode: true }, positionMs: 0 },
    ];
    for (const { meta, positionMs } of earlySignals) {
        if (isProbingPlaybackReady(meta)) setProbingOverlayVisible(overlay, false);
        assert.equal(classes.has('active'), true, `Cancel should stay available at ${positionMs} ms`);
        assert.equal(overlay.inert, false);
        assert.equal(attributes.get('aria-hidden'), 'false');
    }

    const exhausted = { ...connecting, isExhausted: true, isAudioMode: true };
    if (isProbingPlaybackReady(exhausted)) {
        setProbingOverlayVisible(overlay, false);
    }
    assert.equal(classes.has('active'), true);
    assert.equal(overlay.inert, false);
    assert.equal(attributes.get('aria-hidden'), 'false');

    const ready = { ...connecting, isPlaybackReady: true };
    if (isProbingPlaybackReady(ready)) {
        setProbingOverlayVisible(overlay, false);
    }
    assert.equal(classes.has('active'), false);
    assert.equal(overlay.inert, true);
    assert.equal(attributes.get('aria-hidden'), 'true');

    const closeHandlerStart = playerJs.indexOf("document.getElementById('probingCloseBtn').addEventListener('click'");
    const closeHandlerEnd = playerJs.indexOf("document.getElementById('probingRetryBtn')", closeHandlerStart);
    assert.ok(closeHandlerStart >= 0 && closeHandlerEnd > closeHandlerStart);
    const closeHandler = playerJs.slice(closeHandlerStart, closeHandlerEnd);
    assert.match(closeHandler, /!pOverlay\.classList\.contains\('active'\)/);
    assert.match(closeHandler, /pOverlay\.inert/);
    assert.match(closeHandler, /triggerExit\(\)/);
});

test('the Connecting metadata branch has no timed dismissal fallback', () => {
    const branchStart = playerJs.indexOf('} else if (meta.isProbing === false) {');
    const branchEnd = playerJs.indexOf('// Handle Exhausted / Failure State', branchStart);
    assert.ok(branchStart >= 0 && branchEnd > branchStart, 'The production metadata branch was not found');
    const branch = playerJs.slice(branchStart, branchEnd);
    assert.match(branch, /isProbingPlaybackReady\(meta\)/);
    assert.doesNotMatch(branch, /setTimeout|probingDismissTimer/);

    const stateStart = playerJs.indexOf('const handleStateUpdate = (s) => {');
    const stateEnd = playerJs.indexOf('// Expose globally so input handlers can use it', stateStart);
    assert.ok(stateStart >= 0 && stateEnd > stateStart, 'The production state-update handler was not found');
    const stateHandler = playerJs.slice(stateStart, stateEnd);
    assert.match(stateHandler, /globalIsPlaying = !!s\.isPlaying/);
    assert.doesNotMatch(stateHandler, /dismissProbingOverlay/);

    const audioStart = playerJs.indexOf('const isAudioActive = !!meta.isAudioMode;');
    const audioEnd = playerJs.indexOf('} else {', audioStart);
    assert.ok(audioStart >= 0 && audioEnd > audioStart, 'The production audio state branch was not found');
    const audioBranch = playerJs.slice(audioStart, audioEnd);
    assert.match(audioBranch, /isProbingPlaybackReady\(meta\)/);
    assert.doesNotMatch(audioBranch, /globalIsPlaying|currentPosMs > 50|meta\.isProbing === false/);

    const exhaustedStart = playerJs.indexOf('if (meta.isExhausted === true) {', branchEnd);
    const exhaustedEnd = playerJs.indexOf('\n        } else {', exhaustedStart);
    assert.ok(exhaustedStart > branchEnd && exhaustedEnd > exhaustedStart, 'The production exhausted-state branch was not found');
    const exhaustedBranch = playerJs.slice(exhaustedStart, exhaustedEnd);
    assert.match(exhaustedBranch, /pPlayBtn\.style\.display = 'none'/);
    assert.match(exhaustedBranch, /normActions\.style\.display = 'flex'/);
    assert.match(html, /<button id="probingCloseBtn" class="probing-btn close">[\s\S]*?Cancel/);
});

test('the production WebView template injects the same player.js tested above', () => {
    assert.match(composeSource, /loadPlayerUiResource\("\/player-ui\/player\.js"\)/);
    assert.match(composeSource, /replace\("\/\* JS_INJECT \*\/", jsContent\)/);
    const generatedHtml = html.replace('/* CSS_INJECT */', css).replace('/* JS_INJECT */', playerJs);
    assert.doesNotMatch(generatedHtml, /\/\* JS_INJECT \*\//);
    assert.match(generatedHtml, /function isProbingPlaybackReady\(/);
});
