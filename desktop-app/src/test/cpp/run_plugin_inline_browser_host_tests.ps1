param(
    [Parameter(Mandatory=$true)][string]$HostDirectory
)
$ErrorActionPreference='Stop'
$root=Join-Path ([IO.Path]::GetTempPath()) ('orbit-inline-host-test-'+[guid]::NewGuid())
New-Item -ItemType Directory $root|Out-Null
$processes=New-Object 'System.Collections.Generic.List[System.Diagnostics.Process]'
function Equal($actual,$expected,$label){
    if($actual -cne $expected){throw "$label expected [$expected] got [$actual]"}
    Write-Output "PASS $label"
}
function Hex([string]$value){return ([BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes($value))).Replace('-','').ToLowerInvariant()}
function Unhex([string]$value){
    $bytes=New-Object byte[] ($value.Length/2)
    for($i=0;$i -lt $bytes.Length;$i++){$bytes[$i]=[Convert]::ToByte($value.Substring($i*2,2),16)}
    return [Text.Encoding]::UTF8.GetString($bytes)
}
function ReadReply($p){
    $task=$p.StandardOutput.ReadLineAsync()
    if(!$task.Wait(35000)){throw 'Browser host reply timed out'}
    if($null -eq $task.Result){throw 'Browser host exited before replying'}
    return $task.Result
}
function SendCommand($p,[string]$command){
    $p.StandardInput.WriteLine($command);$p.StandardInput.Flush()
    return ReadReply $p
}
function StartSession([string]$name){
    $dir=Join-Path $root $name
    New-Item -ItemType Directory $dir|Out-Null
    Copy-Item (Join-Path $HostDirectory 'OrbitInlineBrowserHost.exe'),(Join-Path $HostDirectory 'WebView2Loader.dll') $dir
    $info=New-Object Diagnostics.ProcessStartInfo
    $info.FileName=Join-Path $dir 'OrbitInlineBrowserHost.exe'
    $info.WorkingDirectory=$dir;$info.UseShellExecute=$false
    $info.RedirectStandardInput=$true;$info.RedirectStandardOutput=$true
    $info.CreateNoWindow=$true
    $p=[Diagnostics.Process]::Start($info)
    $processes.Add($p)
    if((ReadReply $p) -cne 'READY'){throw 'Browser host failed to initialize'}
    return $p
}
function LoadHtml($p,[string]$html){
    Equal (SendCommand $p ('LOAD '+(Hex $html))) 'OK ' 'document load'
}
function EvalJs($p,[string]$script){
    $line=SendCommand $p ('EVAL '+(Hex $script))
    if(!$line.StartsWith('OK ')){throw "Script rejected: $line"}
    return Unhex ($line.Substring(3))
}
$listener=$null
try{
    $one=StartSession 'one'
    Equal (SendCommand $one ('EVAL '+(Hex '42'))) 'ERR NO_DOCUMENT' 'evaluate before document'
    Equal (SendCommand $one 'LOAD zz') 'ERR INVALID_PAYLOAD' 'invalid hex'
    Equal (SendCommand $one 'UNKNOWN 00') 'ERR INVALID_PAYLOAD' 'embedded null'
    Equal (SendCommand $one 'UNKNOWN 41') 'ERR INVALID_COMMAND' 'unknown operation'
    LoadHtml $one '<!doctype html><title>Orbit fixture</title><p id="v">Orbit</p><script>window.answer=42</script>'
    Equal (EvalJs $one 'window.answer') '42' 'number result'
    Equal (EvalJs $one 'document.getElementById("v").textContent') '"Orbit"' 'string result'
    Equal (EvalJs $one 'location.origin') '"null"' 'opaque origin'
    Equal (EvalJs $one 'document.title') '"Orbit fixture"' 'document title'
    Equal (EvalJs $one '({n:42,ok:true})') '{"n":42,"ok":true}' 'JSON result without double encoding'
    Equal (EvalJs $one 'null') 'null' 'null result'
    # The proxy object itself may exist even with AreHostObjectsAllowed=false.
    # The host also verifies the settings before reporting READY and never registers objects.
    $access=EvalJs $one '(()=>{try{return typeof chrome.webview.hostObjects.sync.orbitFixture}catch(e){return "denied"}})()'
    if($access -notin @('"undefined"','"denied"')){throw "Unexpected native host object access: $access"}
    'PASS no fixture host object accessible'
    $two=StartSession 'two'
    LoadHtml $two '<!doctype html><script>window.answer=7</script>'
    Equal (EvalJs $two 'window.answer') '7' 'separate session value'
    Equal (EvalJs $one 'window.answer') '42' 'original session unchanged'
    LoadHtml $one '<!doctype html><p>Second document</p>'
    Equal (EvalJs $one 'typeof window.answer') '"undefined"' 'document replacement'
    Equal (EvalJs $one 'document.body.textContent') '"Second document"' 'new document content'
    # Controlled loopback only. The browser must not reach the listener.
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
    $listener.Start()
    $port=$listener.LocalEndpoint.Port
    LoadHtml $one ('<!doctype html><img src="http://127.0.0.1:'+$port+'/fixture"><p>Offline fixture</p>')
    Start-Sleep -Milliseconds 300
    Equal ($listener.Pending()) $false 'loopback resource blocked before transport'
    $listener.Stop();$listener=$null
    Equal (SendCommand $one 'CLOSE') 'OK ' 'close first session'
    if(!$one.WaitForExit(10000)){throw 'First session failed to terminate'}
    Equal $one.ExitCode 0 'first session exit'
    Equal (EvalJs $two 'window.answer') '7' 'other session survives close'
    $two.StandardInput.Close()
    if(!$two.WaitForExit(10000)){throw 'EOF did not terminate second session'}
    Equal $two.ExitCode 0 'EOF closes session'
    'INLINE_BROWSER_HOST_TESTS_PASSED'
}finally{
    if($listener){$listener.Stop()}
    foreach($p in $processes){if(!$p.HasExited){$p.Kill();$p.WaitForExit(5000)|Out-Null};$p.Dispose()}
    for($i=0;$i -lt 15 -and (Test-Path $root);$i++){Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue;if(Test-Path $root){Start-Sleep -Milliseconds 200}}
    if(Test-Path $root){throw "Temporary browser profiles remain locked: $root"}
}
