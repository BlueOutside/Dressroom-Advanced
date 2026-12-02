param(
    [Parameter(Mandatory)][string]$JadxJar,
    [string]$BuildDir = '.build',
    [string]$Corpus = '',
    [string[]]$ExtraApk = @(),
    [string]$AndroidSdk = "$env:USERPROFILE/AppData/Local/Android/Sdk"
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$project=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if(!$Corpus){$Corpus=Join-Path $PSScriptRoot 'corpus.json'}
$config=Get-Content -LiteralPath $Corpus -Raw | ConvertFrom-Json
if($config.schema -ne 1){throw 'Unknown shim corpus schema'}
$buildRoot=[IO.Path]::GetFullPath((Join-Path $project $BuildDir))
$module=Join-Path $buildRoot 'module.jar'
if(!(Test-Path -LiteralPath $module)){throw 'Build the module first, or pass its -BuildDir.'}
$jar=(Resolve-Path -LiteralPath $JadxJar).Path
$android=Join-Path $AndroidSdk 'platforms/android-36/android.jar'
$output=Join-Path $buildRoot 'shim-matrix'
$classes=Join-Path $output 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$classpath="$jar;$android;$module"
& javac -J-Xmx512m --release 17 -encoding UTF-8 -cp $classpath -d $classes `
    (Join-Path $PSScriptRoot 'Matrix.java') (Join-Path $PSScriptRoot '../apk-audit/Scan.java')
if($LASTEXITCODE -ne 0){throw 'Shim matrix compilation failed'}
$extra=@{}
foreach($apk in $ExtraApk){
    $resolved=(Resolve-Path -LiteralPath $apk).Path
    $hash=(Get-FileHash -LiteralPath $resolved -Algorithm SHA256).Hash
    if(@($config.apks | Where-Object {$_.sha256 -eq $hash}).Count -eq 0){throw "Unreviewed APK hash: $resolved. Add an explicit corpus expectation first."}
    $extra[$hash]=$resolved
}
$results=[Collections.Generic.List[object]]::new()
foreach($entry in $config.apks){
    $apk=if($extra.ContainsKey($entry.sha256)){$extra[$entry.sha256]}elseif($entry.path){Join-Path $project $entry.path}else{$null}
    $status='SKIP';$detail='Optional APK not supplied'
    if($apk -and (Test-Path -LiteralPath $apk)){
        if((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -ne $entry.sha256){
            $status='FAIL';$detail='APK hash changed; review its ABI expectation'
        }else{
            $lines=@(& java -Xms32m -Xmx512m -XX:+UseSerialGC -cp "$classes;$classpath" `
                    dev.denver.dressroomadvanced.Matrix $entry.role $entry.abi $apk 2>&1)
            $status=if($LASTEXITCODE -eq 0){'PASS'}else{'FAIL'}
            $detail=($lines | ForEach-Object {"$_"}) -join "`n"
        }
    }elseif($entry.required){$status='FAIL';$detail='Required corpus APK is missing'}
    $results.Add([pscustomobject]@{id=$entry.id;role=$entry.role;abi=$entry.abi;sha256=$entry.sha256;status=$status;detail=$detail})
    Write-Output "$status $($entry.id): $detail"
}
ConvertTo-Json -InputObject @($results.ToArray()) -Depth 4 | Set-Content -LiteralPath (Join-Path $output 'results.json') -Encoding utf8
$failed=@($results | Where-Object {$_.status -eq 'FAIL'}).Count
$passed=@($results | Where-Object {$_.status -eq 'PASS'}).Count
$skipped=@($results | Where-Object {$_.status -eq 'SKIP'}).Count
Write-Output "Shim declarations/call sites: $passed passed, $failed failed, $skipped skipped. This is not a device rendering test."
if($failed){throw "$failed shim corpus checks failed"}
