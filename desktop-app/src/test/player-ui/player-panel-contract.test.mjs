import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const sourceDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../main/resources/player-ui');
const html = readFileSync(path.join(sourceDir, 'player.html'), 'utf8');
const playerJs = readFileSync(path.join(sourceDir, 'player.js'), 'utf8');

function panelMarkup(panelId) {
    const openingTags = /<div\b[^>]*>/gi;
    let match;
    while ((match = openingTags.exec(html)) !== null) {
        const id = match[0].match(/\bid\s*=\s*["']([^"']+)["']/i)?.[1];
        if (id !== panelId) continue;

        const tags = /<\/?div\b[^>]*>/gi;
        tags.lastIndex = openingTags.lastIndex;
        let depth = 1;
        let nested;
        while ((nested = tags.exec(html)) !== null) {
            if (/^<\//.test(nested[0])) depth -= 1;
            else depth += 1;
            if (depth === 0) return html.slice(match.index, tags.lastIndex);
        }
        assert.fail(`Panel ${panelId} has no closing div`);
    }
    assert.fail(`Panel ${panelId} was not found`);
}

function containsId(markup, id) {
    return new RegExp(`\\bid\\s*=\\s*["']${id}["']`, 'i').test(markup);
}

test('Sources contains provider links without video, audio, or subtitle track lists', () => {
    const sources = panelMarkup('sourcesPopover');
    assert.ok(containsId(sources, 'serversList'));
    for (const id of ['videoList', 'audioList', 'subList']) {
        assert.equal(containsId(sources, id), false, `Sources must not contain ${id}`);
    }
});

test('Tracks contains Video and Audio choices without sources or subtitle tools', () => {
    const tracks = panelMarkup('tracksPopover');
    assert.ok(containsId(tracks, 'videoList'));
    assert.ok(containsId(tracks, 'audioList'));
    for (const id of ['serversList', 'subList', 'subSearchQuery', 'uploadSubBtn']) {
        assert.equal(containsId(tracks, id), false, `Tracks must not contain ${id}`);
    }
});

test('CC contains subtitle tracks, upload, and online search controls', () => {
    const cc = panelMarkup('ccPopover');
    for (const id of ['subList', 'subSearchQuery', 'uploadSubBtn', 'popoverSearchSubsBtn']) {
        assert.ok(containsId(cc, id), `CC must contain ${id}`);
    }
});

test('a single native video track uses actual resolution metadata over its height-only name', () => {
    assert.match(playerJs,
        /const rawName = nativeVideoTracks\.length === 1 && meta\.resolution\s*\?\s*formatResolutionLabel\(meta\.resolution\)\s*:\s*\(t\.name \|\|/);
});

// Test the actual production encoder, rather than a duplicate implementation.
test('untrusted inline event arguments survive HTML parsing as literal strings', () => {
    const source = playerJs.match(/const escapeHtml = \\(str\\) => \\{[\\s\\S]*?\\n    \\};/)[0];
    const inline = playerJs.match(/const inlineString = [^\\n]+;/)[0];
    const encode = new Function(source + '\\n' + inline + '\\nreturn inlineString;')();
    const decodeAttribute = value => value.replace(/&(quot|#39|lt|gt|amp);/g, (_, key) => ({quot: '"', '#39': "'", lt: '<', gt: '>', amp: '&'})[key]);
    for (const input of ["O'Brien", 'a"b<&>', 'x\\\\y', 'line\\nnext', 'https://example.invalid/a?x=1&y=2', '🧪']) {
        const encoded = encode(input);
        assert.doesNotMatch(encoded, /["'<>]/);
        assert.equal(JSON.parse(decodeAttribute(encoded)), input);
    }
    assert.doesNotMatch(playerJs, /onclick="[^\\n]*'\\$\\{t\\.(?:url|id)\\}'/);
    assert.doesNotMatch(playerJs, /src="\\$\\{(?:ep\\.posterUrl|actor\\.image)\\}"/);
});
