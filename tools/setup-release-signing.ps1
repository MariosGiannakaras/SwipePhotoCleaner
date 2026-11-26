# Run once on the repository owner's Windows computer. The private signing
# key is stored locally as a password-protected PKCS12 file, never in Git.
# Requires a JDK (keytool) and authenticated GitHub CLI (gh).
$ErrorActionPreference = 'Stop'
$repo = 'MariosGiannakaras/SwipePhotoCleaner'
$names = @('SPC_RELEASE_KEYSTORE_B64','SPC_RELEASE_KEYSTORE_PASSWORD','SPC_RELEASE_CERT_SHA256')
Get-Command gh,keytool -ErrorAction Stop | Out-Null
function Set-SigningSecret([string]$Name, [string]$Value) {
    if ($Name -notin $names) { throw 'Unexpected secret name.' }
    # Write exact bytes without PowerShell's implicit newline or putting secret
    # content in process arguments. All input is ASCII (base64, hex, password).
    $start = New-Object System.Diagnostics.ProcessStartInfo
    $start.FileName = (Get-Command gh).Source
    $start.Arguments = "secret set $Name --repo $repo"
    $start.UseShellExecute = $false
    $start.RedirectStandardInput = $true
    $process = [System.Diagnostics.Process]::Start($start)
    try {
        $process.StandardInput.Write($Value)
        $process.StandardInput.Close()
        $process.WaitForExit()
        if ($process.ExitCode -ne 0) { throw "Secret $Name setup failed; inspect partial setup before retrying." }
    } finally { $process.Dispose() }
}
gh auth status
if ($LASTEXITCODE -ne 0) { throw 'Sign in to GitHub CLI with gh auth login first.' }

# Refuse to replace an existing signing configuration. Updating an app with
# a different certificate is not an upgrade. A partial setup requires
# inspection, not blindly overwriting secrets.
$existingJson = gh secret list --repo $repo --json name
if ($LASTEXITCODE -ne 0) { throw 'Cannot list repository Actions secrets.' }
$existing = @($existingJson | ConvertFrom-Json | ForEach-Object { $_.name })
if (@($names | Where-Object { $_ -in $existing }).Count -gt 0) {
    throw 'Signing secret(s) already exist. Do not rotate or overwrite; inspect existing setup.'
}
$dir = Join-Path $HOME 'SwipePhotoCleaner-signing'
$keystore = Join-Path $dir 'release.p12'
$cert = Join-Path $dir 'certificate.der'
New-Item -ItemType Directory -Force $dir | Out-Null
$password = Read-Host 'Choose/enter the private keystore password (12+ characters)' -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)
try {
    $env:SPC_RELEASE_KEYSTORE_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    if ($env:SPC_RELEASE_KEYSTORE_PASSWORD -notmatch '^[!-~]{12,}$') { throw 'Use at least 12 printable ASCII characters without spaces.' }
    if (-not (Test-Path -LiteralPath $keystore)) {
        & keytool -genkeypair -keystore $keystore -storetype PKCS12 -alias swipephotocleaner -keyalg RSA -keysize 3072 -validity 10950 -dname 'CN=SwipePhotoCleaner' -storepass:env SPC_RELEASE_KEYSTORE_PASSWORD
        if ($LASTEXITCODE -ne 0) { throw 'Could not generate signing key.' }
    }
    & keytool -exportcert -keystore $keystore -storetype PKCS12 -alias swipephotocleaner -storepass:env SPC_RELEASE_KEYSTORE_PASSWORD -file $cert
    if ($LASTEXITCODE -ne 0) { throw 'Could not read certificate with the supplied password.' }
    $digest = (Get-FileHash -LiteralPath $cert -Algorithm SHA256).Hash.ToLowerInvariant()
    # Send via stdin to GitHub's encrypted Actions secrets API, not logs/files.
    Set-SigningSecret 'SPC_RELEASE_KEYSTORE_B64' ([Convert]::ToBase64String([IO.File]::ReadAllBytes($keystore)))
    Set-SigningSecret 'SPC_RELEASE_KEYSTORE_PASSWORD' $env:SPC_RELEASE_KEYSTORE_PASSWORD
    Set-SigningSecret 'SPC_RELEASE_CERT_SHA256' $digest
    Write-Host "Signing secrets configured. Keep a private backup of $keystore and its password."
    Write-Host "Public signing certificate SHA-256: $digest"
} finally {
    Remove-Item Env:SPC_RELEASE_KEYSTORE_PASSWORD -ErrorAction SilentlyContinue
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    Remove-Item -LiteralPath $cert -ErrorAction SilentlyContinue
    $password.Dispose()
}
