# The WhiteGame launcher verifies the supplied script before the approved elevated session runs it.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$kind = [string]$manifest.kind
$adapter = [string]$manifest.adapter
$usesTun = $manifest.usesTun -ne $false
$proxyPort = [int]$manifest.proxyPort
if ($kind -notin @('wireguard', 'amnezia', 'xray', 'dns')) { throw 'Invalid Windows network backend.' }
if ($kind -ne 'dns' -and $adapter -cnotmatch '^WG[0-9a-f]{10}$') { throw 'Invalid tunnel name.' }
$lease = [guid]::Parse($manifest.lease).ToString()
$private = Join-Path $env:ProgramData ('WhiteGame-' + $lease)
$stopPath = Join-Path $session 'stop'
$statePath = Join-Path $session 'status.json'
$encoding = [Text.UTF8Encoding]::new($false)
$suffix = if ($kind -eq 'xray') { '.json' } else { '.conf' }
$configPath = Join-Path $private ($adapter + $suffix)
$dnsPath = Join-Path $private 'dns-snapshot.json'
$prefix = if ($kind -eq 'amnezia') { 'AmneziaWGTunnel$' } else { 'WireGuardTunnel$' }
$serviceName = $prefix + $adapter
# Console SharePoint: the adapter a console reaches this PC through (cable or Mobile hotspot).
$shareTo = [string]$manifest.share
if ($shareTo -and ($kind -eq 'dns' -or $shareTo.Length -gt 256 -or $shareTo -eq $adapter)) { throw 'Invalid console sharing adapter.' }
$shareState = $null

function Write-Status($phase, $detail, $counters = @{}) {
    $status = @{ phase = $phase; detail = $detail; worker = $workerId }
    foreach ($entry in $counters.GetEnumerator()) { $status[$entry.Key] = $entry.Value }
    $pending = Join-Path $session ('status-' + [guid]::NewGuid().ToString() + '.tmp')
    [IO.File]::WriteAllText($pending, ($status | ConvertTo-Json -Compress), $encoding)
    try {
        if ([IO.File]::Exists($statePath)) { [IO.File]::Replace($pending, $statePath, [NullString]::Value) }
        else { [IO.File]::Move($pending, $statePath) }
    } finally {
        if ([IO.File]::Exists($pending)) { [IO.File]::Delete($pending) }
    }
}

function Keep-Running {
    if ([IO.File]::Exists($stopPath)) { return $false }
    $owner = Get-Process -Id $ownerProcessId -ErrorAction SilentlyContinue
    return $null -ne $owner -and $owner.StartTime.ToUniversalTime() -eq $ownerStarted
}

function New-PrivateDirectory {
    if (Test-Path -LiteralPath $private) { throw 'Windows network session already exists.' }
    $security = [System.Security.AccessControl.DirectorySecurity]::new()
    $security.SetAccessRuleProtection($true, $false)
    foreach ($id in @('S-1-5-18', 'S-1-5-32-544')) {
        $sid = [System.Security.Principal.SecurityIdentifier]::new($id)
        $rule = [System.Security.AccessControl.FileSystemAccessRule]::new(
            $sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'
        )
        $security.AddAccessRule($rule)
    }
    [void][IO.Directory]::CreateDirectory($private, $security)
}

function Start-Cli($file, $arguments) {
    # Keep the original process handle so fast GUI executables still expose an exit code.
    $info = [Diagnostics.ProcessStartInfo]::new($file, $arguments)
    $info.WorkingDirectory = $private
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($info)
    try {
        $out = $process.StandardOutput.ReadToEndAsync()
        $err = $process.StandardError.ReadToEndAsync()
        if (!$process.WaitForExit(15000)) {
            $process.Kill()
            throw 'The Windows tunnel client did not respond.'
        }
        $code = $process.ExitCode
        if ($code -ne 0) {
            $operation = ($arguments -split ' ', 2)[0]
            $detail = if ($err.Wait(1500)) { $err.Result.Trim() } else { '' }
            if (!$detail -and $out.Wait(1500)) { $detail = $out.Result.Trim() }
            $detail = $detail -replace '[A-Za-z0-9+/]{43}=', '[key]'
            if ($detail.Length -gt 240) { $detail = $detail.Substring(0, 240) }
            throw "The Windows tunnel client rejected $operation (exit code $code). $detail"
        }
    } finally {
        $process.Dispose()
    }
}

function Test-OwnedService {
    $service = Get-CimInstance -ClassName Win32_Service -Filter ("Name = '" + $serviceName + "'")
    if ($null -eq $service) { return $false }
    if ($service.PathName -notlike '*/tunnelservice *' -or
        $service.PathName.IndexOf($configPath, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw 'The Windows service name belongs to another tunnel.'
    }
    return $true
}

function Start-Xray {
    $stdout = Join-Path $private 'xray-output'
    $stderr = Join-Path $private 'xray-error'
    return Start-Process -FilePath $engine -ArgumentList ('run -config "' + $configPath + '"') -WindowStyle Hidden -WorkingDirectory ([IO.Path]::GetDirectoryName($engine)) -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
}

function Stop-Xray($process) {
    if (!$process -or $process.HasExited) { return }
    # Xray restores Wintun settings when it receives a console interrupt.
    try {
        if (!('WhiteGame.NativeConsole' -as [type])) {
            Add-Type -Namespace WhiteGame -Name NativeConsole -MemberDefinition @'
[DllImport("kernel32.dll")] public static extern bool FreeConsole();
[DllImport("kernel32.dll")] public static extern bool AttachConsole(uint processId);
[DllImport("kernel32.dll")] public static extern uint GetConsoleProcessList([Out] uint[] processes, uint count);
[DllImport("kernel32.dll")] public static extern bool GenerateConsoleCtrlEvent(uint eventType, uint processGroup);
private delegate bool CtrlHandler(uint eventType);
private static readonly CtrlHandler ignoreBreak = (eventType) => eventType == 1;
[DllImport("kernel32.dll", EntryPoint = "SetConsoleCtrlHandler")]
private static extern bool RegisterHandler(CtrlHandler handler, bool add);
public static bool ProtectFromBreak() { return RegisterHandler(ignoreBreak, true); }
'@
        }
        [void][WhiteGame.NativeConsole]::FreeConsole()
        if ([WhiteGame.NativeConsole]::AttachConsole([uint32]$process.Id)) {
            try {
                $occupants = [uint32[]]::new(3)
                $count = [WhiteGame.NativeConsole]::GetConsoleProcessList($occupants, 3)
                $isolated = $count -eq 2 -and $occupants -contains [uint32]$PID -and $occupants -contains [uint32]$process.Id
                if ($isolated -and [WhiteGame.NativeConsole]::ProtectFromBreak() -and
                    [WhiteGame.NativeConsole]::GenerateConsoleCtrlEvent(1, 0) -and $process.WaitForExit(5000)) { return }
            } finally {
                [void][WhiteGame.NativeConsole]::FreeConsole()
            }
        }
    } catch {
        # A force stop remains available if the process has no private console.
    }
    if (!$process.HasExited) { Stop-Process -InputObject $process -Force }
    if (!$process.WaitForExit(5000)) { throw 'Xray is still shutting down.' }
}

function Clear-XrayRoutes {
    # The pinned Xray core derives its Wintun adapter GUID from the adapter name.
    $md5 = [Security.Cryptography.MD5]::Create()
    try {
        $identity = [guid]::new($md5.ComputeHash($encoding.GetBytes($adapter)))
    } finally {
        $md5.Dispose()
    }
    $network = Get-NetAdapter -Name $adapter -IncludeHidden -ErrorAction SilentlyContinue |
        Where-Object { [guid]$_.InterfaceGuid -eq $identity } | Select-Object -First 1
    if (!$network) { return }
    $routes = @(Get-NetRoute -InterfaceIndex $network.ifIndex -PolicyStore ActiveStore -ErrorAction SilentlyContinue |
        Where-Object { $_.RouteMetric -eq 0 -and $_.NextHop -in @('0.0.0.0', '::') })
    if ($routes.Count) { Remove-NetRoute -InputObject $routes -Confirm:$false }
}

function Wait-TunnelAdapter($process = $null) {
    $deadline = [DateTime]::UtcNow.AddSeconds(26)
    $nextReport = [DateTime]::UtcNow.AddSeconds(2)
    do {
        if (!(Keep-Running)) { return }
        if ([DateTime]::UtcNow -ge $nextReport) {
            Write-Status 'starting' 'Waiting for the Windows tunnel adapter.'
            $nextReport = [DateTime]::UtcNow.AddSeconds(2)
        }
        if ($null -ne $process -and $process.HasExited) {
            throw 'Xray could not start. Check the profile and the connection mode.'
        }
        if ($proxyPort -and !(Get-NetTCPConnection -LocalAddress '127.0.0.1' -LocalPort $proxyPort -State Listen -OwningProcess $process.Id -ErrorAction SilentlyContinue)) {
            Start-Sleep -Milliseconds 400
            continue
        }
        if (!$usesTun) { return }
        $network = Get-NetAdapter -Name $adapter -IncludeHidden -ErrorAction SilentlyContinue
        if ($network -and $network.Status -eq 'Up') {
            if ($kind -ne 'xray') {
                $service = Get-Service -Name $serviceName -ErrorAction SilentlyContinue
                if ($service -and $service.Status -eq 'Running') { return }
            } else {
                $route = Get-NetRoute -InterfaceIndex $network.ifIndex -ErrorAction SilentlyContinue |
                    Where-Object { $_.RouteMetric -eq 0 } | Select-Object -First 1
                if ($route) { return }
            }
        }
        Start-Sleep -Milliseconds 400
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Windows could not start the selected connection mode.'
}

function Read-TunnelCounters {
    $counters = @{}
    if ($kind -eq 'xray') {
        $stats = Get-NetAdapterStatistics -Name $adapter -ErrorAction SilentlyContinue
        if ($stats) {
            $counters.rx = [long]$stats.ReceivedBytes
            $counters.tx = [long]$stats.SentBytes
        }
        return $counters
    }
    $executable = if ($kind -eq 'amnezia') { 'awg.exe' } else { 'wg.exe' }
    $cli = Join-Path ([IO.Path]::GetDirectoryName($engine)) $executable
    if (Test-Path -LiteralPath $cli -PathType Leaf) {
        $rx = 0L; $tx = 0L
        $transfer = @(& $cli show $adapter transfer 2>$null)
        foreach ($line in $transfer) {
            $values = $line -split '\s+'
            if ($values.Length -ge 3) { $rx += [long]$values[1]; $tx += [long]$values[2] }
        }
        if ($transfer.Count -gt 0) { $counters.rx = $rx; $counters.tx = $tx }
        $latest = 0L
        foreach ($line in @(& $cli show $adapter latest-handshakes 2>$null)) {
            $values = $line -split '\s+'
            if ($values.Length -ge 2) { $latest = [Math]::Max($latest, [long]$values[1]) }
        }
        if ($latest -gt 0) { $counters.handshake = [Math]::Max(0L, [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() - $latest) }
    }
    return $counters
}

function Test-CloudflareTunnelRoute($interfaceIndex) {
    $route = Find-NetRoute -RemoteIPAddress '1.1.1.1' -ErrorAction SilentlyContinue |
        Where-Object DestinationPrefix | Select-Object -Last 1
    if ($route) { return $route.InterfaceIndex -eq $interfaceIndex }
}

function Dns-ServerList($value) {
    return @($value | Where-Object { $_ } | ForEach-Object { [Net.IPAddress]::Parse([string]$_).ToString() })
}

function Read-StaticDns($guid, $family) {
    $driver = if ($family -eq 'IPv4') { 'Tcpip' } else { 'Tcpip6' }
    $key = "HKLM:\SYSTEM\CurrentControlSet\Services\$driver\Parameters\Interfaces\" + ([guid]$guid).ToString('B')
    $static = Get-ItemPropertyValue -LiteralPath $key -Name NameServer -ErrorAction SilentlyContinue
    Dns-ServerList (($static -join ',') -split '[,\s]+')
}

function Get-DnsChanges {
    $adapters = @(Get-NetRoute -DestinationPrefix @('0.0.0.0/0', '::/0') -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty InterfaceIndex -Unique)
    foreach ($index in $adapters) {
        $network = Get-NetAdapter -InterfaceIndex $index -IncludeHidden -ErrorAction SilentlyContinue
        if (!$network -or $network.Status -ne 'Up') { continue }
        $guid = [guid]$network.InterfaceGuid
        foreach ($family in @('IPv4', 'IPv6')) {
            $applied = @(Dns-ServerList ($manifest.servers | Where-Object { ($_ -like '*:*') -eq ($family -eq 'IPv6') }))
            if (!$applied.Count) { continue }
            $entry = Get-DnsClientServerAddress -InterfaceIndex $index -AddressFamily $family -ErrorAction SilentlyContinue
            if (!$entry) { continue }
            @{ guid = $guid.ToString(); family = $family; applied = $applied; entry = $entry }
        }
    }
}

function Save-And-ApplyDns {
    $changes = @(Get-DnsChanges)
    if (!$changes.Count) { throw 'No active Windows adapter supports the selected DNS addresses.' }
    $snapshot = @($changes | ForEach-Object {
        @{ guid = $_.guid; family = $_.family; applied = $_.applied; original = @(Read-StaticDns $_.guid $_.family) }
    })
    [IO.File]::WriteAllText($dnsPath, (ConvertTo-Json -InputObject $snapshot -Depth 4 -Compress), $encoding)
    foreach ($change in $changes) {
        if (!(Keep-Running)) { break }
        $network = Get-NetAdapter -InterfaceIndex $change.entry.InterfaceIndex -IncludeHidden -ErrorAction SilentlyContinue
        if (!$network -or [guid]$network.InterfaceGuid -ne [guid]$change.guid) {
            throw 'The active Windows network adapter changed.'
        }
        Set-DnsClientServerAddress -InputObject $change.entry -ServerAddresses $change.applied
        $entry = Get-DnsClientServerAddress -InterfaceIndex $change.entry.InterfaceIndex -AddressFamily $change.family
        if (((Dns-ServerList $entry.ServerAddresses) -join ',') -ne ($change.applied -join ',')) {
            throw "Windows did not apply the requested $($change.family) DNS settings."
        }
    }
    Clear-DnsClientCache
    return $snapshot
}

function Read-AppliedDns($snapshot) {
    $changes = @(Get-DnsChanges)
    if (!$changes.Count) { return }
    foreach ($change in $changes) {
        if (!($snapshot | Where-Object { $_.guid -eq $change.guid -and $_.family -eq $change.family }) -or
            ((Dns-ServerList $change.entry.ServerAddresses) -join ',') -ne ($change.applied -join ',')) { return }
    }
    $verified = @($changes | ForEach-Object { $_.applied } | Select-Object -Unique)
    $manifest.servers | Where-Object { [Net.IPAddress]::Parse($_).ToString() -in $verified }
}

$nrptComment = 'WhiteGame DNS override'

function Remove-WhiteGameNrpt {
    # Every rule WhiteGame made, including one left behind by a session that crashed.
    Get-DnsClientNrptRule -ErrorAction SilentlyContinue | Where-Object { $_.Comment -eq $nrptComment } |
        ForEach-Object { Remove-DnsClientNrptRule -Name $_.Name -Force -ErrorAction Stop }
}

function Set-WhiteGameNrpt($servers) {
    Remove-WhiteGameNrpt
    # One policy rule for every name ('.'): the chosen resolvers win over each adapter's own DNS,
    # including IPv6 resolvers the router hands out, which an IPv4-only change leaves active.
    Add-DnsClientNrptRule -Namespace '.' -NameServers $servers -Comment $nrptComment -ErrorAction Stop | Out-Null
    Clear-DnsClientCache
}

function Test-WhiteGameNrpt($servers) {
    $rule = Get-DnsClientNrptRule -ErrorAction SilentlyContinue | Where-Object { $_.Comment -eq $nrptComment } | Select-Object -First 1
    if (!$rule) { return $false }
    if ($null -eq $servers) { return $true }
    return ((Dns-ServerList $rule.NameServers) -join ',') -eq ($servers -join ',')
}

function Test-WhiteGameTunnel {
    [bool](Get-NetAdapter -IncludeHidden -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -cmatch '^WG[0-9a-f]{10}$' -and $_.Status -eq 'Up' })
}

function Sync-WhiteGameNrpt($servers) {
    # A connected tunnel brings its own DNS, which the rule would override: step aside until it closes.
    if (Test-WhiteGameTunnel) {
        if (Test-WhiteGameNrpt $null) { Remove-WhiteGameNrpt; Clear-DnsClientCache }
    } elseif (!(Test-WhiteGameNrpt $servers)) {
        Set-WhiteGameNrpt $servers
    }
}

function Restore-Dns {
    $nrptFailure = $null
    try { Remove-WhiteGameNrpt } catch { $nrptFailure = 'Windows did not remove the DNS policy rule. ' + $_.Exception.Message }
    if (!(Test-Path -LiteralPath $dnsPath -PathType Leaf)) {
        if ($nrptFailure) { throw $nrptFailure }
        return
    }
    # Windows PowerShell emits a JSON array as one object on the pipeline.
    $changes = ConvertFrom-Json -InputObject ([IO.File]::ReadAllText($dnsPath, $encoding))
    $allAdapters = @(Get-NetAdapter -IncludeHidden)
    $restoreFailures = @()
    foreach ($change in $changes) {
        try {
            $network = $allAdapters | Where-Object { [guid]$_.InterfaceGuid -eq [guid]$change.guid } | Select-Object -First 1
            if (!$network) { throw 'Reconnect the Windows network adapter and restore DNS again.' }
            $configured = @(Read-StaticDns $change.guid $change.family)
            if (($configured -join ',') -ne ((Dns-ServerList $change.applied) -join ',')) { continue }
            $entry = Get-DnsClientServerAddress -InterfaceIndex $network.ifIndex -AddressFamily $change.family
            $original = @(Dns-ServerList $change.original)
            if ($original.Count -gt 0) {
                Set-DnsClientServerAddress -InputObject $entry -ServerAddresses $original
            } else {
                Set-DnsClientServerAddress -InputObject $entry -ResetServerAddresses
            }
            $restored = @(Read-StaticDns $change.guid $change.family)
            if (($restored -join ',') -ne ($original -join ',')) {
                throw "Windows did not restore the previous $($change.family) DNS configuration."
            }
            if ($original.Count -gt 0) {
                $entry = Get-DnsClientServerAddress -InterfaceIndex $network.ifIndex -AddressFamily $change.family
                if (((Dns-ServerList $entry.ServerAddresses) -join ',') -ne ($original -join ',')) {
                    throw "Windows did not restore the previous $($change.family) resolver list."
                }
            }
        } catch { $restoreFailures += $_.Exception.Message }
    }
    Clear-DnsClientCache
    if ($nrptFailure) { $restoreFailures += $nrptFailure }
    if ($restoreFailures.Count) { throw ($restoreFailures -join ' ') }
}

function Set-ConsoleSharing($enable) {
    if (!$shareTo) { return }
    if ($enable) {
        # Sharing to the internet adapter would readdress it and cut this PC off.
        $internet = @(Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue | ForEach-Object {
            (Get-NetAdapter -InterfaceIndex $_.ifIndex -IncludeHidden -ErrorAction SilentlyContinue).Name
        })
        if ($shareTo -in $internet) { throw 'Choose an adapter other than the one this PC uses for internet.' }
    }
    $sharing = New-Object -ComObject HNetCfg.HNetShare
    $found = 0
    foreach ($connection in @($sharing.EnumEveryConnection)) {
        $name = $sharing.NetConnectionProps.Invoke($connection).Name
        if ($name -ne $adapter -and $name -ne $shareTo) { continue }
        $found++
        $config = $sharing.INetSharingConfigurationForINetConnection.Invoke($connection)
        # 0 shares the tunnel as the public side; 1 hands addresses to the console side.
        if ($enable) { $config.EnableSharing($(if ($name -eq $adapter) { 0 } else { 1 })) }
        elseif ($config.SharingEnabled) { $config.DisableSharing() }
    }
    if ($enable -and $found -lt 2) { throw 'Windows did not find the console sharing adapter.' }
}

function Enable-ConsoleSharing {
    if (!$shareTo) { return }
    try {
        Set-ConsoleSharing $true
        $script:shareState = 'on'
    } catch {
        $script:shareState = $_.Exception.Message
    }
}

function Stop-Session {
    if (!(Test-Path -LiteralPath $private -PathType Container)) { return }
    if ($kind -eq 'dns') { Restore-Dns }
    else { try { Set-ConsoleSharing $false } catch { } }
    if ($kind -eq 'xray') {
        Stop-Xray $core
        if ($recover) {
            $workers = Get-CimInstance -ClassName Win32_Process | Where-Object {
                $_.ExecutablePath -eq $engine -and $_.CommandLine -and
                $_.CommandLine.IndexOf($configPath, [StringComparison]::OrdinalIgnoreCase) -ge 0
            }
            foreach ($worker in $workers) {
                Stop-Xray (Get-Process -Id $worker.ProcessId -ErrorAction SilentlyContinue)
            }
        }
        if ($usesTun) { Clear-XrayRoutes }
    } elseif ($kind -ne 'dns' -and (Test-OwnedService)) {
        Start-Cli $engine ('/uninstalltunnelservice ' + $adapter)
        $deadline = [DateTime]::UtcNow.AddSeconds(10)
        while ((Get-Service -Name $serviceName -ErrorAction SilentlyContinue) -and [DateTime]::UtcNow -lt $deadline) {
            Start-Sleep -Milliseconds 220
        }
        if ((Get-Service -Name $serviceName -ErrorAction SilentlyContinue)) { throw 'The tunnel service has not shut down.' }
    }
    foreach ($file in @($configPath, $dnsPath, (Join-Path $private 'cli-output'), (Join-Path $private 'cli-error'),
        (Join-Path $private 'xray-output'), (Join-Path $private 'xray-error'))) {
        [IO.File]::Delete($file)
    }
    [IO.Directory]::Delete($private)
}

$core = $null
$failure = $null
$ownsSession = $false
try {
    if ($recover) {
        $ownsSession = $true
        Write-Status 'starting' 'Restoring prior Windows network settings…'
    } else {
        $owner = Get-Process -Id $ownerProcessId -ErrorAction Stop
        $ownerStarted = $owner.StartTime.ToUniversalTime()
        if (!(Keep-Running)) { return }
        Write-Status 'starting' 'Starting the Windows network session…'
        New-PrivateDirectory
        $ownsSession = $true
        if ($kind -eq 'dns') {
            $dnsSnapshot = @(Save-And-ApplyDns)
            $policyServers = @(Dns-ServerList $manifest.servers)
            # The policy rule is what makes the choice stick; without it IPv6 resolvers keep answering.
            # A Windows build without NRPT still gets the adapter change, and the status says so.
            $policy = $true
            try { Sync-WhiteGameNrpt $policyServers } catch { $policy = $false }
            $applied = @(Read-AppliedDns $dnsSnapshot)
            if (Keep-Running) {
                if ($applied.Count -ne $manifest.servers.Count) { throw 'Windows did not apply all selected DNS addresses.' }
                Write-Status 'running' 'Windows DNS override is active.' @{ dns = $applied; policy = $policy }
            }
            while (Keep-Running) {
                Start-Sleep -Seconds 2
                if (!(Keep-Running)) { break }
                if ($policy) { try { Sync-WhiteGameNrpt $policyServers } catch { } }
                $applied = @()
                try { $applied = @(Read-AppliedDns $dnsSnapshot) } catch { }
                if ($applied.Count -ne $manifest.servers.Count) { $applied = @() }
                Write-Status 'running' 'Windows DNS override session' @{ dns = $applied; policy = $policy }
            }
        } else {
            $data = [IO.File]::ReadAllBytes((Join-Path $session ($adapter + $suffix)))
            $hash = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($data)).Replace('-', '')
            if ($hash -ne $manifest.payloadSha) { throw 'The staged tunnel config changed before startup.' }
            $placeholder = '"@whitegame-physical-interface@"'
            $text = $encoding.GetString($data)
            if ($kind -eq 'xray' -and $text.Contains($placeholder)) {
                # The adapter that carries the default route before the tunnel claims it.
                $physical = Find-NetRoute -RemoteIPAddress '1.1.1.1' -ErrorAction SilentlyContinue |
                    Where-Object { $_.InterfaceAlias -and $_.InterfaceAlias -cnotmatch '^WG[0-9a-f]{10}$' } |
                    Select-Object -Last 1
                if (!$physical) { throw 'No active internet adapter was found for the tunnel.' }
                $data = $encoding.GetBytes($text.Replace($placeholder, (ConvertTo-Json -InputObject ([string]$physical.InterfaceAlias))))
            }
            [IO.File]::WriteAllBytes($configPath, $data)
            $data = $null
            [IO.File]::Delete((Join-Path $session ($adapter + $suffix)))
            if ($kind -eq 'xray') { $core = Start-Xray }
            else {
                if (Get-Service -Name $serviceName -ErrorAction SilentlyContinue) { throw 'The Windows tunnel name is already in use.' }
                Start-Cli $engine ('/installtunnelservice "' + $configPath + '"')
                Set-Service -Name $serviceName -StartupType Manual
            }
            Wait-TunnelAdapter $core
            Enable-ConsoleSharing
            $restarts = 0
            while (Keep-Running) {
                $alive = if ($kind -eq 'xray') { !$core.HasExited }
                    else { (Get-Service -Name $serviceName -ErrorAction SilentlyContinue).Status -eq 'Running' }
                if (!$alive) {
                    if (!$manifest.reconnect -or $restarts -ge 2) { throw 'The Windows tunnel stopped.' }
                    $restarts++
                    Write-Status 'starting' 'Reconnecting the Windows tunnel…'
                    Start-Sleep -Seconds 1
                    if (!(Keep-Running)) { break }
                    if ($kind -eq 'xray') { $core = Start-Xray }
                    else { Start-Service -Name $serviceName }
                    Wait-TunnelAdapter $core
                    # A restarted tunnel is a new connection for Windows sharing.
                    Enable-ConsoleSharing
                }
                $counters = @{}
                if ($usesTun) {
                    try { $counters = Read-TunnelCounters } catch { }
                    $network = $null
                    try {
                        $network = Get-NetAdapter -Name $adapter -IncludeHidden
                        $counters['dns'] = @(Dns-ServerList (Get-DnsClientServerAddress -InterfaceIndex $network.ifIndex).ServerAddresses)
                    } catch { }
                    if ($network) {
                        try { $counters['cloudflareIpv4OnTunnel'] = Test-CloudflareTunnelRoute $network.ifIndex } catch { }
                    }
                }
                if ($shareState) { $counters['share'] = $shareState }
                $detail = if (!$usesTun) { 'Xray proxy running' }
                    elseif ($kind -eq 'xray') { 'Xray tunnel running' }
                    elseif ($counters.ContainsKey('handshake')) { 'Tunnel running' }
                    else { 'Tunnel running · waiting for first handshake' }
                Write-Status 'running' $detail $counters
                Start-Sleep -Seconds 2
            }
        }
    }
} catch {
    $failure = $_.Exception.Message
} finally {
    $restoreFailure = $null
    if ($ownsSession) {
        try { Write-Status 'stopping' 'Restoring prior Windows network settings…' } catch { }
        try { Stop-Session } catch { $restoreFailure = $_.Exception.Message }
    }
    if ($restoreFailure) {
        $detail = if ($failure) { $failure + ' ' } else { '' }
        Write-Status 'recovery' ($detail + 'Windows could not restore the network settings. ' + $restoreFailure)
    }
    elseif ($failure) { Write-Status 'failed' $failure }
    else { Write-Status 'stopped' 'Windows network settings restored.' }
}
