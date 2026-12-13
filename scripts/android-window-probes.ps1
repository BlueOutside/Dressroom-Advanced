function New-AndroidWindowProbeApk([string]$Root,[string]$Tools,[string]$AndroidJar,[string]$Dex) {
    $folder=Join-Path $Root 'window-harness'
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $manifest=Join-Path $folder 'AndroidManifest.xml'
    @'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.denver.dressroomadvanced.probe">
  <uses-sdk android:minSdkVersion="36" android:targetSdkVersion="36" />
  <queries><package android:name="com.samsung.android.app.dressroom" /></queries>
  <application android:debuggable="true" android:supportsRtl="true" android:label="Dressroom probe harness" android:theme="@android:style/Theme.Material.NoActionBar">
    <activity android:name="dev.denver.dressroomadvanced.AndroidProbeActivity" android:exported="true" android:excludeFromRecents="true" />
  </application>
</manifest>
'@ | Set-Content -LiteralPath $manifest -Encoding utf8
    $apk=Join-Path $folder 'unsigned.apk'
    Invoke-ProjectTool (Join-Path $Tools 'aapt2.exe') @('link','-o',$apk,'-I',$AndroidJar,'--manifest',$manifest)
    Invoke-ProjectTool jar @('--update','--file',$apk,'-C',$Dex,'classes.dex')
    $aligned=Join-Path $folder 'aligned.apk'
    Invoke-ProjectTool (Join-Path $Tools 'zipalign.exe') @('-f','4',$apk,$aligned)
    $key=Join-Path $folder 'test.jks'
    if(!(Test-Path -LiteralPath $key)) {
        Invoke-ProjectTool keytool @('-genkeypair','-keystore',$key,'-alias','probe','-storepass','android','-keypass','android',
            '-dname','CN=Isolated Android probe','-keyalg','RSA','-validity','365','-noprompt')
    }
    $signed=Join-Path $folder 'probe.apk'
    Invoke-ProjectTool (Join-Path $Tools 'apksigner.bat') @('sign','--ks',$key,'--ks-key-alias','probe','--ks-pass','pass:android',
        '--key-pass','pass:android','--out',$signed,$aligned)
    return $signed
}

function Invoke-AndroidWindowProbe([string]$Adb,[string]$Name,[string]$ResultDirectory) {
    $token=[Guid]::NewGuid().ToString('N')
    $package='dev.denver.dressroomadvanced.probe'
    & $Adb shell am force-stop $package | Out-Null
    Invoke-ProjectTool $Adb @('shell','input','keyevent','KEYCODE_WAKEUP') | Out-Null
    Invoke-ProjectTool $Adb @('shell','am','start','-n',"$package/dev.denver.dressroomadvanced.AndroidProbeActivity",'--es','probe',$Name,'--es','token',$token) | Out-Null
    $timer=[Diagnostics.Stopwatch]::StartNew()
    while($timer.Elapsed.TotalSeconds -lt 30) {
        $text=@(& $Adb shell run-as $package cat "files/$token.json" 2>$null)
        if($LASTEXITCODE -eq 0) {
            $json=$text -join "`n"
            $json | Set-Content -LiteralPath (Join-Path $ResultDirectory "$Name.json") -Encoding utf8
            $result=$json | ConvertFrom-Json
            if($result.token -ne $token -or $result.probe -ne $Name){throw 'Unexpected window probe result'}
            if(!$result.passed){throw "$Name failed:`n$($result.error)"}
            $result.output.TrimEnd() -split "`n" | Write-Output
            return
        }
        Start-Sleep -Milliseconds 200
    }
    & $Adb shell am force-stop $package | Out-Null
    throw "$Name timed out waiting for its real test window. No passing result was recorded."
}
