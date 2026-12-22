# Continue Watching trace analysis

Run on a text export containing Android tracing_mark_write events from one
homogeneous batch of selections. Use only the disposable benchmark package.
The first selection is excluded as warmup. Supply the version, content kind
and expected cache path explicitly.

    node analyze_trace.cjs batch.txt 1.0.0.35 movie warm samples.csv

The CSV retains incomplete samples. The JSON summary reports selection-relative
times for intent, screen draw, identity, first provider link, stream load and
first rendered frame. The warm path requires a cache-hit marker and the cold
path requires a details-request marker. p95 uses nearest rank.

The script does not drive the app, verify saved episode or position, establish
provider identity, or validate that the trace belongs to the supplied version.
Verify those separately on the device. Capture separate batches for each
version, media kind and cache state. Retain raw traces and count failures.
Trace export must retain the app's synchronous section markers. A missing
marker can indicate capture loss or an incomplete playback.
