import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const source = readFileSync(path.resolve(
    path.dirname(fileURLToPath(import.meta.url)), '../../main/resources/player-ui/player.js',
), 'utf8');

test('WebView messages have one listener whether the bridge is immediate or delayed', () => {
    const readyIndex = source.lastIndexOf('    // Ready only after');
    assert.ok(readyIndex >= 0);
    // Registration belongs to the guarded startup block below.
    assert.doesNotMatch(source.slice(0, readyIndex), /webview\.addEventListener\('message'/);
    const bootstrap = source.slice(readyIndex);

    for (const delayed of [false, true]) {
        const listeners = [];
        const bridge = { addEventListener: (type, fn) => {
            assert.equal(type, 'message');
            listeners.push(fn);
        }};
        const window = { chrome: delayed ? {} : { webview: bridge } };
        const document = { readyState: 'complete' };
        let tick = () => {};
        const messages = [];
        const run = new Function('window', 'document', 'send', 'handleMessage', 'setInterval', 'clearInterval', bootstrap);
        run(window, document, () => {}, message => messages.push(message), fn => { tick = fn; return 1; }, () => {});
        if (delayed) window.chrome.webview = bridge;
        for (let i = 0; i < 5; i++) tick();
        assert.equal(listeners.length, 1);
        listeners.forEach(listener => listener({ data: { type: 'show_toast', message: 'Switching' } }));
        assert.equal(messages.length, 1);
    }
});

test('ready is sent once after both DOM and bridge are available', () => {
    const bootstrap = source.slice(source.lastIndexOf('    // Ready only after'));
    for (const bridgeFirst of [true, false]) {
        const messages = [];
        const listeners = [];
        const bridge = { addEventListener: (_, fn) => listeners.push(fn) };
        const window = { chrome: {} };
        let domReady;
        const document = { readyState: 'loading', addEventListener: (_, fn) => { domReady = fn; } };
        let tick;
        const run = new Function('window', 'document', 'send', 'handleMessage', 'setInterval', 'clearInterval', bootstrap);
        run(window, document, type => messages.push(type), () => {}, fn => { tick = fn; return 1; }, () => {});
        if (bridgeFirst) window.chrome.webview = bridge;
        else { document.readyState = 'complete'; domReady(); }
        tick();
        assert.deepEqual(messages, []);
        if (bridgeFirst) { document.readyState = 'complete'; domReady(); }
        else window.chrome.webview = bridge;
        for (let i = 0; i < 5; i++) tick();
        assert.deepEqual(messages, ['ui_ready']);
        assert.equal(listeners.length, 1);
    }
});
