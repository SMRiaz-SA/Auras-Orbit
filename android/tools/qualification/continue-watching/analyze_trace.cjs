/* Summarize homogeneous Continue Watching batches from atrace text exports.
 * First selection is warmup. Each subsequent selection starts a new sample.
 */
const fs = require('node:fs');
const path = require('node:path');
const [trace, version, kind, cache, output] = process.argv.slice(2);
if (!output || !['movie','series'].includes(kind) || !['warm','cold'].includes(cache)) {
  console.error('Usage: node analyze_trace.cjs trace version movie|series warm|cold output.csv');
  process.exit(2);
}
const markers = {
  'Orbit.Continue.ResumeSelected':'selected',
  'Orbit.Continue.ResumeIntent':'intent',
  'Orbit.Continue.ResumeScreenDrawn':'draw',
  'Orbit.Continue.ResumeDetailsCacheHit':'cache_hit',
  'Orbit.Continue.ResumeDetailsRequest':'details_request',
  'Orbit.Continue.ResumeIdentityReady':'identity',
  'Orbit.Player.FirstProviderLink':'link',
  'Orbit.Player.FirstStreamLoadStarted':'load',
  'Orbit.Player.FirstRenderedFrame':'frame'
};
const samples = [];
let current;
for (const line of fs.readFileSync(trace,'utf8').split(/\r?\n/)) {
  const m = line.match(/\s(\d+\.\d+):\s+(?:tracing_mark_write|trace_marker):\s+([BF])\|\d+\|([^\s|]+)/);
  if (!m || !markers[m[3]]) continue;
  const key = markers[m[3]], time = Number(m[1]);
  // The first rendered frame is the end of an asynchronous trace section.
  if (m[2] !== (key === 'frame' ? 'F' : 'B')) continue;
  if (key === 'selected') { current = {selected:time}; samples.push(current); }
  else if (current && current[key] === undefined) current[key] = time;
}
const required = ['intent','draw','identity','link','load','frame'];
const expected = cache === 'warm' ? 'cache_hit' : 'details_request';
const rows = samples.map((s,i) => {
  const missing = [...required,expected].filter(k => s[k] === undefined);
  const ordered = ['intent','draw','identity','link','load','frame'];
  for (let j = 1; j < ordered.length; j++) {
    const before = ordered[j-1], after = ordered[j];
    if (s[before] !== undefined && s[after] !== undefined && s[before] > s[after])
      missing.push('out_of_order:' + before + ':' + after);
  }
  const row = {version,kind,cache,sample:i,warmup:i===0,missing:missing.join('|')};
  for (const k of required) row[k+'_ms'] = s[k] === undefined ? '' : ((s[k]-s.selected)*1000).toFixed(3);
  return row;
});
const fields = ['version','kind','cache','sample','warmup','missing',...required.map(k=>k+'_ms')];
const escape = value => '"' + String(value).replaceAll('"','""') + '"';
fs.mkdirSync(path.dirname(output),{recursive:true});
fs.writeFileSync(output,[fields.join(','),...rows.map(r=>fields.map(k=>escape(r[k])).join(','))].join('\n')+'\n');
const good = rows.slice(1).filter(r=>!r.missing);
const metrics_ms = {};
for (const k of required) {
  const v = good.map(r=>Number(r[k+'_ms'])).sort((a,b)=>a-b), n=v.length;
  if (n) metrics_ms[k] = {median:(v[Math.floor((n-1)/2)]+v[Math.floor(n/2)])/2,p95:v[Math.ceil(n*.95)-1],max:v[n-1]};
}
console.log(JSON.stringify({selections:rows.length,measured_complete:good.length,measured_incomplete:Math.max(0,rows.length-1)-good.length,metrics_ms},null,2));
if (rows.length !== 31 || good.length !== 30) process.exitCode = 1;
