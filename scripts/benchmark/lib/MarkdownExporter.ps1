function Format-MarkdownTable {
    param(
        [string[]]$Headers,
        [string[]]$Alignments, # 'L' or 'R'
        [System.Collections.ArrayList]$Rows
    )

    $colCount = $Headers.Count
    $widths = New-Object int[] $colCount

    for ($i = 0; $i -lt $colCount; $i++) {
        $widths[$i] = $Headers[$i].Length
    }

    foreach ($row in $Rows) {
        for ($i = 0; $i -lt $colCount; $i++) {
            $cellLen = if ($row[$i] -ne $null) { $row[$i].ToString().Length } else { 0 }
            if ($cellLen -gt $widths[$i]) {
                $widths[$i] = $cellLen
            }
        }
    }

    $ratioCols = @("Fanout", "Clean (0 DRC)", "Fully-Routed", "Timeouts", "Failures")
    for ($i = 0; $i -lt $colCount; $i++) {
        if ($ratioCols -contains $Headers[$i] -and $widths[$i] -lt 18) {
            $widths[$i] = 18
        }
    }

    $sb = [System.Text.StringBuilder]::new()

    # Headers
    [void]$sb.Append("|")
    for ($i = 0; $i -lt $colCount; $i++) {
        $pad = $Headers[$i].PadRight($widths[$i])
        [void]$sb.Append(" $pad |")
    }
    [void]$sb.AppendLine()

    # Separators
    [void]$sb.Append("|")
    for ($i = 0; $i -lt $colCount; $i++) {
        $align = $Alignments[$i]
        if ($align -eq 'R') {
            $cell = ([string]::new('-', $widths[$i] - 1) + ":")
        } else {
            $cell = (":" + [string]::new('-', $widths[$i] - 1))
        }
        [void]$sb.Append(" $cell |")
    }
    [void]$sb.AppendLine()

    # Data Rows
    foreach ($row in $Rows) {
        [void]$sb.Append("|")
        for ($i = 0; $i -lt $colCount; $i++) {
            $align = $Alignments[$i]
            $val = if ($row[$i] -ne $null) { $row[$i].ToString() } else { "" }
            if ($align -eq 'R') {
                $padded = $val.PadLeft($widths[$i])
            } else {
                $padded = $val.PadRight($widths[$i])
            }
            [void]$sb.Append(" $padded |")
        }
        [void]$sb.AppendLine()
    }

    return $sb.ToString()
}

function Get-NormalizedScoreEntry {
    param($Run, [hashtable]$NormalizedScores = $null)

    if (-not $NormalizedScores -or -not $Run) { return $null }
    $cacheKey = if ($Run.cache_key) { [string]$Run.cache_key } else { $null }
    if ($cacheKey -and $NormalizedScores.ContainsKey($cacheKey)) {
        return $NormalizedScores[$cacheKey]
    }
    return $null
}

function Get-RunScoreValue {
    param($Run, [hashtable]$NormalizedScores = $null)

    $entry = Get-NormalizedScoreEntry $Run $NormalizedScores
    if ($entry -and $entry.router_score -ne $null) {
        return [double]$entry.router_score
    }
    if ($Run.quality.quality_score -ne $null) { return [double]$Run.quality.quality_score }
    return $null
}

function Test-RunIsTimedOut {
    param($Run)

    if ($null -eq $Run -or $null -eq $Run.exit) { return $false }
    if ($Run.exit.timed_out -eq $true) { return $true }
    if ($Run.exit.state -eq "TIMED_OUT") { return $true }
    if ($Run.log_analysis -and $Run.log_analysis.timed_out -eq $true) { return $true }
    return $false
}

function Test-RunIsFailed {
    param($Run, [hashtable]$NormalizedScores = $null)

    $entry = Get-NormalizedScoreEntry $Run $NormalizedScores
    if ($entry -and $entry.is_failed -eq $true) {
        return $true
    }
    if ($Run.exit.crashed -eq $true) { return $true }
    if ($Run.exit.code -ne $null -and $Run.exit.code -ne 0) { return $true }
    if ($Run.exit.state -and $Run.exit.state -eq "FAILED") { return $true }
    $score = Get-RunScoreValue $Run $NormalizedScores
    if ($score -eq $null) { return $true }
    return $false
}

function Export-MarkdownReport {
    param(
        [Hashtable]$Cache,
        [string]$MdPath,
        [string]$ChartDataPath,
        [string]$FixturesDir = (Get-BenchmarkFixturesDir),
        [hashtable]$NormalizedScores = $null
    )

    $runs = Get-ActiveBenchmarkRuns $Cache $FixturesDir
    Write-Host "     Processing $($runs.Count) active benchmark runs across fixtures..."

    $grouped = $runs | Group-Object -Property { $_.fixture.relative_path } | Sort-Object -Property Name
    $groupedByFolder = $runs | Group-Object -Property { $_.fixture.group } | Sort-Object -Property Name

    $sb = [System.Text.StringBuilder]::new()
    $ts = (Get-Date).ToString("yyyy-MM-dd HH:mm:ss")
    $sysInfo = Get-SystemInfo
    [void]$sb.AppendLine("# Freerouting Nightly Benchmarks Report")
    [void]$sb.AppendLine("Generated on: $ts")
    [void]$sb.AppendLine("System: $($sysInfo.cpu_name) ($($sysInfo.cpu_physical_cores) Cores, $($sysInfo.total_ram_gb) GB RAM)")
    [void]$sb.AppendLine()
    [void]$sb.AppendLine("This report lists the latest benchmark run results for each Freerouting version and fixture combination.")
    [void]$sb.AppendLine()

    # --- Multi-Tier Summary Tables ---
    $catalogLookup = @{}
    $catalogBudgetLookup = @{}
    $catalogTierT = @{}
    $catalogPath = Join-Path $FixturesDir "PCBench\catalog.json"
    if (Test-Path $catalogPath) {
        try {
            $cat = Get-Content $catalogPath -Raw | ConvertFrom-Json
            foreach ($b in $cat.boards) {
                $catalogLookup[$b.board_id] = $b.tier
                if ($b.timeout_budget) {
                    $catalogBudgetLookup[$b.board_id] = $b.timeout_budget
                }
                if ($b.tier_t -eq $true -or ($b.tags -and ($b.tags -contains "tier-t"))) {
                    $catalogTierT[$b.board_id] = $true
                }
            }
        } catch {}
    }

    $getTierFn = {
        param($r)
        $rel = [string]$r.fixture.relative_path
        if ($rel -match 'PCBench[/\\]([^/\\]+)') {
            $boardId = $Matches[1]
            if ($catalogLookup.ContainsKey($boardId)) {
                return [string]$catalogLookup[$boardId]
            }
        }
        if ($r.fixture.tier) { return [string]$r.fixture.tier }
        return "Other"
    }

    $isTierTFn = {
        param($r)
        $rel = [string]$r.fixture.relative_path
        if ($rel -match 'PCBench[/\\]([^/\\]+)') {
            return $catalogTierT.ContainsKey($Matches[1])
        }
        return $false
    }

    $buildSummaryTableFn = {
        param(
            [string]$Title,
            [System.Collections.IEnumerable]$TargetRuns,
            [string]$Description = ""
        )

        $runsList = @($TargetRuns)
        if ($runsList.Count -eq 0) { return "" }

        $groupedByFixture = $runsList | Group-Object -Property { $_.fixture.relative_path }
        $versionStats = @{}

        foreach ($verGroup in ($runsList | Group-Object -Property { $_.binary.version_label })) {
            $version = $verGroup.Name
            $fixtureCount = 0
            $failures = 0
            $timeouts = 0
            $perfects = 0
            $allRouted = 0
            $totalSeconds = 0.0
            $avgScoreValues = [System.Collections.ArrayList]::new()

            foreach ($fixtureGroup in $groupedByFixture) {
                $versionRuns = $fixtureGroup.Group | Where-Object { $_.binary.version_label -eq $version }
                if (-not $versionRuns) { continue }

                $latestRun = $versionRuns | Sort-Object -Property { $_.run_at } -Descending | Select-Object -First 1
                $fixtureCount++

                $failed = Test-RunIsFailed $latestRun $NormalizedScores
                $isTimeout = (Test-RunIsTimedOut $latestRun)
                if ($isTimeout) { $timeouts++ }
                if ($failed) { $failures++ }

                $unrouted = if ($latestRun.quality.unrouted_connections -ne $null) {
                    [int]$latestRun.quality.unrouted_connections
                } elseif ($latestRun.quality.final_unrouted -ne $null) {
                    [int]$latestRun.quality.final_unrouted
                } else { $null }

                $violations = if ($latestRun.quality.clearance_violations -ne $null) {
                    [int]$latestRun.quality.clearance_violations
                } else { $null }

                $score = Get-RunScoreValue $latestRun $NormalizedScores

                $unfixable = if ($latestRun.quality.unfixable_clearance_violations -ne $null) {
                    [int]$latestRun.quality.unfixable_clearance_violations
                } else { 0 }

                $routerViol = if ($latestRun.quality.router_introduced_violations -ne $null) {
                    [int]$latestRun.quality.router_introduced_violations
                } else { $null }

                $isClean = if ($routerViol -ne $null) {
                    $routerViol -eq 0
                } else {
                    $violations -ne $null -and $violations -le $unfixable
                }

                if (-not $failed -and $unrouted -ne $null -and $unrouted -eq 0) {
                    $allRouted++
                    if ($isClean) {
                        $perfects++
                    }
                }

                $effectiveScore = if (-not $failed -and $score -ne $null) { $score } else { 0.0 }
                [void]$avgScoreValues.Add($effectiveScore)

                if ($latestRun.quality -and $latestRun.quality.wall_clock_seconds -ne $null) {
                    $totalSeconds += [double]$latestRun.quality.wall_clock_seconds
                }
            }

            $avgScore = $null
            if ($avgScoreValues.Count -gt 0) {
                $avgScore = (($avgScoreValues | Measure-Object -Average).Average)
            }

            $versionStats[$version] = [PSCustomObject]@{
                Version      = $version
                FixtureCount = $fixtureCount
                Perfects     = $perfects
                AllRouted    = $allRouted
                Timeouts     = $timeouts
                Failures     = $failures
                TotalMinutes = ($totalSeconds / 60.0)
                AvgScore     = $avgScore
            }
        }

        $avgScoreStats = @($versionStats.Values | Where-Object { $_.AvgScore -ne $null })
        $maxAvgScore = $null
        if ($avgScoreStats.Count -gt 0) {
            $maxAvgScore = ($avgScoreStats | Measure-Object -Property AvgScore -Maximum).Maximum
        }

        $summaryHeaders = @("Version", "Fixtures", "Clean (0 DRC)", "Fully-Routed", "Timeouts", "Failures", "Total Time", "Avg. Score")
        $summaryAlignments = @("L", "R", "R", "R", "R", "R", "R", "R")
        $summaryRows = [System.Collections.ArrayList]::new()

        $formatRatioPctFn = {
            param([int]$c, [int]$t)
            if ($t -le 0) { return "N/A" }
            $cStr = "{0,4}" -f $c
            $tStr = "{0,4}" -f $t
            $pct = ([double]$c / [double]$t) * 100.0
            $pStr = $pct.ToString("F1", [System.Globalization.CultureInfo]::InvariantCulture).PadLeft(5)
            return "$cStr/$tStr ($pStr%)"
        }

        foreach ($stat in ($versionStats.Values | Sort-Object -Property Version)) {
            $tot = $stat.FixtureCount
            $perfStr = & $formatRatioPctFn $stat.Perfects $tot
            $allStr  = & $formatRatioPctFn $stat.AllRouted $tot
            $toStr   = & $formatRatioPctFn $stat.Timeouts $tot
            $failStr = & $formatRatioPctFn $stat.Failures $tot

            $totalTimeStr = if ($stat.TotalMinutes -ne $null) {
                $stat.TotalMinutes.ToString("F1", [System.Globalization.CultureInfo]::InvariantCulture)
            } else {
                "0.0"
            }

            $avgScoreStr = if ($stat.AvgScore -ne $null) {
                $formatted = $stat.AvgScore.ToString("F1", [System.Globalization.CultureInfo]::InvariantCulture)
                if ($maxAvgScore -ne $null -and $stat.AvgScore -eq $maxAvgScore) { "**$formatted**" } else { $formatted }
            } else {
                "N/A"
            }

            [void]$summaryRows.Add(@(
                $stat.Version,
                $stat.FixtureCount,
                $perfStr,
                $allStr,
                $toStr,
                $failStr,
                $totalTimeStr,
                $avgScoreStr
            ))
        }

        $tableSb = [System.Text.StringBuilder]::new()
        [void]$tableSb.AppendLine("### $Title")
        if ($Description) {
            [void]$tableSb.AppendLine($Description)
        }
        [void]$tableSb.AppendLine()
        [void]$tableSb.AppendLine((Format-MarkdownTable $summaryHeaders $summaryAlignments $summaryRows))
        [void]$tableSb.AppendLine()
        return $tableSb.ToString()
    }

    $buildTimeoutSummaryFn = {
        param(
            [System.Collections.IEnumerable]$TargetRuns
        )

        $runsList = @($TargetRuns)
        if ($runsList.Count -eq 0) { return "" }

        $groupedByFixture = $runsList | Group-Object -Property { $_.fixture.relative_path }
        $versionGroups = @($runsList | Group-Object -Property { $_.binary.version_label } | Sort-Object -Property Name)

        $totalTimeoutsAcrossAll = 0
        $versionTimeoutData = @{}
        $budgetSet = [System.Collections.Generic.HashSet[string]]::new()

        $manifestBudgetCache = @{}
        $getRunBudgetFn = {
            param($r)
            if ($r.job_timeout) { return [string]$r.job_timeout }
            if ($r.settings_snapshot -and $r.settings_snapshot.job_timeout) {
                return [string]$r.settings_snapshot.job_timeout
            }
            if ($r.result_json) {
                $rjRel = [string]$r.result_json
                if ($manifestBudgetCache.ContainsKey($rjRel)) {
                    return [string]$manifestBudgetCache[$rjRel]
                }
                $manifestFull = Resolve-BenchmarkStoredPath $rjRel
                if (-not $manifestFull -or -not (Test-Path $manifestFull)) {
                    $benchmarkDir = Split-Path (Get-BenchmarkFixturesDir) -Parent
                    $manifestFull = Join-Path $benchmarkDir ($rjRel -replace '/', '\')
                }
                if ($manifestFull -and (Test-Path $manifestFull)) {
                    try {
                        $content = [System.IO.File]::ReadAllText($manifestFull)
                        if ($content -match 'job_timeout.:\s*.([^`"]+)') {
                            $found = $Matches[1]
                            $manifestBudgetCache[$rjRel] = $found
                            return [string]$found
                        }
                    } catch {}
                }
            }
            $rel = [string]$r.fixture.relative_path
            if ($rel -match 'PCBench[/\\]([^/\\]+)') {
                $boardId = $Matches[1]
                if ($catalogBudgetLookup.ContainsKey($boardId)) {
                    return [string]$catalogBudgetLookup[$boardId]
                }
            }
            return "00:30:00"
        }

        foreach ($verGroup in $versionGroups) {
            $version = $verGroup.Name
            $vData = @{
                Total = 0
                Autorouter = 0
                Optimizer = 0
                Fanout = 0
                Budgets = [System.Collections.Generic.HashSet[string]]::new()
            }

            foreach ($fixtureGroup in $groupedByFixture) {
                $versionRuns = $fixtureGroup.Group | Where-Object { $_.binary.version_label -eq $version }
                if (-not $versionRuns) { continue }
                $latestRun = $versionRuns | Sort-Object -Property { $_.run_at } -Descending | Select-Object -First 1

                if (-not (Test-RunIsTimedOut $latestRun)) { continue }

                $vData.Total++
                $totalTimeoutsAcrossAll++

                # Budget determination for timed-out run
                $budget = & $getRunBudgetFn $latestRun
                [void]$vData.Budgets.Add($budget)

                # Stage determination
                $optDur = if ($latestRun.phases.optimizer -and $latestRun.phases.optimizer.duration_seconds) {
                    [double]$latestRun.phases.optimizer.duration_seconds
                } else { 0.0 }
                $unrouted = if ($latestRun.quality.unrouted_connections -ne $null) {
                    [int]$latestRun.quality.unrouted_connections
                } elseif ($latestRun.quality.final_unrouted -ne $null) {
                    [int]$latestRun.quality.final_unrouted
                } else { -1 }
                $viol = if ($latestRun.quality.router_introduced_violations -ne $null) {
                    [int]$latestRun.quality.router_introduced_violations
                } elseif ($latestRun.quality.clearance_violations -ne $null) {
                    [int]$latestRun.quality.clearance_violations
                } else { 0 }

                if ($optDur -gt 0 -or ($latestRun.exit.code -eq 0 -and $unrouted -eq 0 -and $viol -le 0)) {
                    $vData.Optimizer++
                } elseif ($latestRun.phases.fanout -and $latestRun.phases.fanout.timed_out -eq $true) {
                    $vData.Fanout++
                } else {
                    $vData.Autorouter++
                }
            }

            if ($vData.Budgets.Count -eq 0) {
                foreach ($fixtureGroup in $groupedByFixture) {
                    $versionRuns = $fixtureGroup.Group | Where-Object { $_.binary.version_label -eq $version }
                    if ($versionRuns) {
                        $sampleRun = $versionRuns | Sort-Object -Property { $_.run_at } -Descending | Select-Object -First 1
                        [void]$vData.Budgets.Add((& $getRunBudgetFn $sampleRun))
                        break
                    }
                }
            }

            $versionTimeoutData[$version] = $vData
        }

        # Show this summary only if there is at least one timeout
        if ($totalTimeoutsAcrossAll -eq 0) {
            return ""
        }

        $formatBudgetRangeFn = {
            param($Budgets)
            if ($null -eq $Budgets -or $Budgets.Count -eq 0) { return "-" }
            $minutes = [System.Collections.Generic.List[int]]::new()
            foreach ($b in $Budgets) {
                try {
                    $ts = [timespan]::Parse($b)
                    [void]$minutes.Add([int]$ts.TotalMinutes)
                } catch {}
            }
            if ($minutes.Count -eq 0) { return "-" }
            $min = ($minutes | Measure-Object -Minimum).Minimum
            $max = ($minutes | Measure-Object -Maximum).Maximum
            if ($min -eq $max) {
                return "${min}m"
            } else {
                return "${min}m-${max}m"
            }
        }

        $headers = @("Version", "Total Timeouts", "Fanout", "Auto-router", "Optimizer", "Job Timeout Budget")
        $alignments = @("L", "R", "R", "R", "R", "R")

        $rows = [System.Collections.ArrayList]::new()
        foreach ($verGroup in $versionGroups) {
            $ver = $verGroup.Name
            $vData = $versionTimeoutData[$ver]
            $budgetRangeStr = & $formatBudgetRangeFn $vData.Budgets
            [void]$rows.Add(@(
                $ver,
                $vData.Total,
                $vData.Fanout,
                $vData.Autorouter,
                $vData.Optimizer,
                $budgetRangeStr
            ))
        }

        $toSb = [System.Text.StringBuilder]::new()
        [void]$toSb.AppendLine("### Timeout Summary")
        [void]$toSb.AppendLine("Breakdown of timeouts by routing stage and configured job timeout budget across all benchmark fixtures.")
        [void]$toSb.AppendLine()
        [void]$toSb.AppendLine((Format-MarkdownTable $headers $alignments $rows))
        [void]$toSb.AppendLine()
        return $toSb.ToString()
    }

    [void]$sb.AppendLine("## Summary")
    [void]$sb.AppendLine()

    # 1. Overall Summary Table
    [void]$sb.Append((& $buildSummaryTableFn "Summary Table (All Tiers Combined)" $runs "Comprehensive performance across all benchmark fixtures."))

    # 1b. Timeout Summary (if any timeouts exist)
    [void]$sb.Append((& $buildTimeoutSummaryFn $runs))

    # Segment by Tier
    $tierBuckets = [ordered]@{
        "T"     = @{ Title = "Tier T: Quick Canary & Improvement Suite (~30m)"; Desc = "Cross-cutting ~30-minute suite combining regression sentinels, fast imperfect boards, and DRC guards." }
        "A"     = @{ Title = "Tier A: Fast Regression Gate (<= 1m)"; Desc = "Fast-solving clean boards (0 unrouted, 0 clearance violations expected)." }
        "B"     = @{ Title = "Tier B: Routine Mixed Suite (1-5m)"; Desc = "Standard 2-4 layer boards combining routine regression checks with fast improvement headroom." }
        "C"     = @{ Title = "Tier C: Challenging / High-Signal (5-18m)"; Desc = "Dense, multi-layer, and plane-heavy boards with high routing sensitivity and improvement headroom." }
        "D"     = @{ Title = "Tier D: Nightly Heavy & Headroom (18-35m)"; Desc = "Hardest boards that still complete cleanly inside the <8h nightly benchmark window." }
        "S"     = @{ Title = "Tier S: Extreme Stress / Release-Only (> 35m)"; Desc = "Multi-hour stress boards excluded from the nightly loop (run opt-in via --tier S)." }
        "Other" = @{ Title = "General / Legacy Golden Fixtures"; Desc = "In-repo regression and golden fixture benchmark suite." }
    }

    foreach ($tKey in $tierBuckets.Keys) {
        if ($tKey -eq "T") {
            $matchingRuns = @($runs | Where-Object { & $isTierTFn $_ })
        } else {
            $matchingRuns = @($runs | Where-Object { (& $getTierFn $_) -eq $tKey })
        }
        if ($matchingRuns.Count -gt 0) {
            $b = $tierBuckets[$tKey]
            [void]$sb.Append((& $buildSummaryTableFn $b.Title $matchingRuns $b.Desc))
        }
    }

    $upArrowGreen = "$([char]0x2191)$([char]::ConvertFromUtf32(0x1F7E2))" # ↑🟢
    $downArrowRed = "$([char]0x2193)$([char]::ConvertFromUtf32(0x1F53B))" # ↓🔻

    # --- Per-Group and Per-Fixture sections ---
    Write-Host "     Rendering summary tables and detail tables for $($groupedByFolder.Count) fixture groups..."
    foreach ($folderGroup in $groupedByFolder) {
        $folderName = $folderGroup.Name
        [void]$sb.AppendLine("## Group: [$folderName](../fixtures/$folderName)")
        [void]$sb.AppendLine()

        $fixturesInFolder = $folderGroup.Group | Group-Object -Property { $_.fixture.relative_path } | Sort-Object -Property Name
        foreach ($fixGroup in $fixturesInFolder) {
            $first = $fixGroup.Group[0]
            $metadata = $first.fixture

            [void]$sb.AppendLine("### Fixture: [$($metadata.filename)](../fixtures/$($metadata.relative_path))")
            [void]$sb.AppendLine()
            $dot = [char]183
            $sup2 = [char]178
            [void]$sb.AppendLine("Size: $([math]::Round($metadata.size_bytes / 1KB, 1)) kB $dot Layers: $($metadata.layer_count) $dot Nets: $($metadata.net_count) $dot Components: $($metadata.component_count) $dot Dimensions: $($metadata.board_width_mm) x $($metadata.board_height_mm) mm ($($metadata.board_area_cm2) cm$sup2) $dot CAD: $($metadata.host_cad) (v$($metadata.host_version))")
            [void]$sb.AppendLine()

            $latestRuns = @()
            $runsByVersion = $fixGroup.Group | Group-Object -Property { $_.binary.version_label }
            foreach ($verGroup in $runsByVersion) {
                $latest = $verGroup.Group | Sort-Object -Property { $_.run_at } -Descending | Select-Object -First 1
                $latestRuns += $latest
            }

            $sortedRuns = $latestRuns | Sort-Object -Property { $_.binary.version_label }

            $tableHeaders = @("Version", "Mode", "Fanout", "Fanout (s)", "Router (s)", "Opt. (s)", "Total (s)", "Passes", "Unrouted", "Violations", "Score", "Heap (MB)", "Alloc (GB)", "Warn/Err", "Notes")
            $tableAlignments = @("L", "L", "R", "R", "R", "R", "R", "R", "R", "R", "R", "R", "R", "R", "L")
            $tableRows = [System.Collections.ArrayList]::new()

            $prevUnrouted = $null
            $prevViolations = $null
            $prevScore = $null

            foreach ($run in $sortedRuns) {
                $ver = $run.binary.version_label
                $mode = if ($run.run_mode) { $run.run_mode } else { "N/A" }

                $fanoutVal = "N/A"
                if ($run.phases.fanout.log_found) {
                    $esc = $run.phases.fanout.escaped_pin_count
                    $tot = $run.phases.fanout.smd_pin_count
                    $pct = $run.phases.fanout.escape_rate_pct
                    if ($tot -gt 0 -and $esc -ne $null) {
                        $escStr = "{0,4}" -f $esc
                        $totStr = "{0,4}" -f $tot
                        $pctStr = ([double]$pct).ToString("F1", [System.Globalization.CultureInfo]::InvariantCulture).PadLeft(5)
                        $fanoutVal = "$escStr/$totStr ($pctStr%)"
                    }
                }

                $fanoutTime = if ($run.phases.fanout.duration_seconds -ne $null) { $run.phases.fanout.duration_seconds.ToString("F2", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }
                $routerTime = if ($run.phases.autorouter.duration_seconds -ne $null) { $run.phases.autorouter.duration_seconds.ToString("F2", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }
                $optTime = if ($run.phases.optimizer.duration_seconds -ne $null) { $run.phases.optimizer.duration_seconds.ToString("F2", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }

                # Compute total time
                $hasTime = $false
                $totalTimeVal = 0.0
                if ($run.phases.fanout.duration_seconds -ne $null) { $totalTimeVal += $run.phases.fanout.duration_seconds; $hasTime = $true }
                if ($run.phases.autorouter.duration_seconds -ne $null) { $totalTimeVal += $run.phases.autorouter.duration_seconds; $hasTime = $true }
                if ($run.phases.optimizer.duration_seconds -ne $null) { $totalTimeVal += $run.phases.optimizer.duration_seconds; $hasTime = $true }
                $totalTime = if ($hasTime) { $totalTimeVal.ToString("F2", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }

                # Passes formatted as fanout+router+optimizer
                $fanoutPassesVal = if ($run.phases.fanout.passes_completed -ne $null) { $run.phases.fanout.passes_completed } else { 0 }
                $routerPassesVal = if ($run.phases.autorouter.passes_completed -ne $null) { $run.phases.autorouter.passes_completed } else { 0 }
                $optimizerPassesVal = if ($run.phases.optimizer.passes_completed -ne $null) { $run.phases.optimizer.passes_completed } else { 0 }
                $fPass = "{0,3}" -f $fanoutPassesVal
                $rPass = "{0,3}" -f $routerPassesVal
                $oPass = "{0,3}" -f $optimizerPassesVal
                $passes = "$fPass+$rPass+$oPass"

                $unroutedVal = if ($run.quality.unrouted_connections -ne $null) {
                    $run.quality.unrouted_connections
                } elseif ($run.quality.final_unrouted -ne $null) {
                    $run.quality.final_unrouted
                } else {
                    $null
                }
                $violationsVal = if ($run.quality.clearance_violations -ne $null) {
                    $run.quality.clearance_violations
                } else {
                    $null
                }
                $scoreVal = Get-RunScoreValue $run $NormalizedScores

                # Compute unrouted cell string
                $unroutedStr = if ($unroutedVal -ne $null) { "$unroutedVal" } else { "N/A" }

                # Compute violations cell string
                $violationsStr = if ($violationsVal -ne $null) { "$violationsVal" } else { "N/A" }

                # Compute score cell string
                $scoreStr = if ($scoreVal -ne $null) { $scoreVal.ToString("F0", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }

                $heap = if ($run.quality.peak_heap_mb -ne $null) { [math]::Round($run.quality.peak_heap_mb).ToString("F0", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }
                $alloc = if ($run.quality.total_allocated_gb -ne $null) { $run.quality.total_allocated_gb.ToString("F1", [System.Globalization.CultureInfo]::InvariantCulture) } else { "N/A" }

                $warns = if ($run.log_analysis.warn_count -ne $null) { $run.log_analysis.warn_count } else { 0 }
                $errs = if ($run.log_analysis.error_count -ne $null) { $run.log_analysis.error_count } else { 0 }
                $warnErrStr = "$warns / $errs"

                # Check / parse notes from cache, fallback to log only when necessary (failures, timeouts, or errors)
                $loadError = $null
                $exceptions = $null
                $logTimedOut = $null
                if ($run.log_analysis.PSObject.Properties['load_error'] -ne $null) {
                    $loadError = $run.log_analysis.load_error
                }
                if ($run.log_analysis.PSObject.Properties['exceptions'] -ne $null) {
                    $exceptions = $run.log_analysis.exceptions
                }
                if ($run.log_analysis.PSObject.Properties['timed_out'] -ne $null) {
                    $logTimedOut = $run.log_analysis.timed_out
                }

                $storedLogPath = if ($run.log_file) {
                    Resolve-BenchmarkStoredPath ([string]$run.log_file)
                } else {
                    $null
                }
                $hasErrorSignal = ($run.exit.crashed -eq $true) -or
                    ($run.exit.code -ne $null -and $run.exit.code -ne 0) -or
                    ($run.exit.state -eq "FAILED") -or
                    (Test-RunIsTimedOut $run) -or
                    ($run.log_analysis.error_count -and $run.log_analysis.error_count -gt 0)

                if ($hasErrorSignal -and ($loadError -eq $null -or $exceptions -eq $null -or $logTimedOut -eq $null) -and
                    $storedLogPath -and (Test-Path $storedLogPath)) {
                    # Fast inspection of small files or tail of large files
                    try {
                        $logFileItem = Get-Item $storedLogPath
                        $tailLines = if ($logFileItem.Length -le 2MB) {
                            Get-Content -Path $storedLogPath -Tail 500 -ErrorAction SilentlyContinue
                        } else {
                            # For large/multi-GB log files, read only the last 256KB
                            $fs = [System.IO.File]::OpenRead($storedLogPath)
                            try {
                                $seekPos = [math]::Max(0L, $fs.Length - 262144L)
                                [void]$fs.Seek($seekPos, [System.IO.SeekOrigin]::Begin)
                                $reader = [System.IO.StreamReader]::new($fs)
                                $tailText = $reader.ReadToEnd()
                                $tailText -split "`r?`n"
                            } finally {
                                $fs.Dispose()
                            }
                        }

                        $foundLoadError = $false
                        $foundExceptions = [System.Collections.Generic.HashSet[string]]::new()
                        $foundTimedOut = $false

                        foreach ($l in $tailLines) {
                            if ($l -match 'Failed to load board|Couldn''t read the input file|Couldn''t load the input file|Cannot load board') {
                                $foundLoadError = $true
                            }
                            if ($l -match 'timed_out|timed out|with timeout:|TIMED_OUT') {
                                $foundTimedOut = $true
                            }
                            if ($l -match '\b([A-Z]\w*(?:Exception|Error))\b') {
                                $matchesObject = [regex]::Matches($l, '\b([A-Z]\w*(?:Exception|Error))\b')
                                foreach ($m in $matchesObject) {
                                    $exc = $m.Groups[1].Value
                                    if ($exc -notin @('Exception', 'Error', 'StandardError', 'ExecutionError')) {
                                        [void]$foundExceptions.Add($exc)
                                    }
                                }
                            }
                        }

                        $loadError = $foundLoadError
                        $exceptions = @($foundExceptions)
                        $logTimedOut = $foundTimedOut
                    } catch {
                        $loadError = $false
                        $exceptions = @()
                        $logTimedOut = $false
                    }

                    # Cache in-memory for the duration of this report run
                    if ($run.log_analysis.PSObject.Properties['load_error'] -eq $null) {
                        $run.log_analysis | Add-Member -NotePropertyName "load_error" -NotePropertyValue $loadError
                    } else {
                        $run.log_analysis.load_error = $loadError
                    }
                    if ($run.log_analysis.PSObject.Properties['exceptions'] -eq $null) {
                        $run.log_analysis | Add-Member -NotePropertyName "exceptions" -NotePropertyValue $exceptions
                    } else {
                        $run.log_analysis.exceptions = $exceptions
                    }
                    if ($run.log_analysis.PSObject.Properties['timed_out'] -eq $null) {
                        $run.log_analysis | Add-Member -NotePropertyName "timed_out" -NotePropertyValue $logTimedOut
                    } else {
                        $run.log_analysis.timed_out = $logTimedOut
                    }
                }

                $notes = @()
                if ($run.exit.crashed -eq $true -or ($run.exit.code -ne $null -and $run.exit.code -ne 0 -and $run.exit.state -eq "FAILED")) {
                    $notes += "FAILED"
                }
                if ((Test-RunIsTimedOut $run) -or $logTimedOut -eq $true) {
                    $notes += "TIMEOUT"
                }
                if ($loadError -eq $true) {
                    $notes += "LOAD ERROR"
                }
                if ($exceptions) {
                    foreach ($exc in $exceptions) {
                        if ($notes -notcontains $exc) {
                            $notes += $exc
                        }
                    }
                }
                $notesStr = if ($notes.Count -gt 0) { $notes -join ", " } else { "" }

                $null = $tableRows.Add(@($ver, $mode, $fanoutVal, $fanoutTime, $routerTime, $optTime, $totalTime, $passes, $unroutedStr, $violationsStr, $scoreStr, $heap, $alloc, $warnErrStr, $notesStr))

                $prevUnrouted = $unroutedVal
                $prevViolations = $violationsVal
                $prevScore = $scoreVal
            }

            [void]$sb.AppendLine((Format-MarkdownTable $tableHeaders $tableAlignments $tableRows))
            [void]$sb.AppendLine()
        }
    }

    [System.IO.File]::WriteAllText($MdPath, $sb.ToString(), [System.Text.UTF8Encoding]::new($false))

    # --- 3. Chart Data JSON Export ---
    $chartData = @()
    foreach ($run in $runs) {
        $scoreNullable = Get-RunScoreValue $run $NormalizedScores
        $chartScore = if ($scoreNullable -ne $null) { $scoreNullable } else { 0.0 }
        $chartUnrouted = if ($run.quality.unrouted_connections -ne $null) { $run.quality.unrouted_connections } elseif ($run.quality.final_unrouted -ne $null) { $run.quality.final_unrouted } else { 0 }

        $chartData += @{
            fixture  = $run.fixture.filename
            version  = $run.binary.version_label
            date     = $run.run_at
            score    = [double]$chartScore
            unrouted = [int]$chartUnrouted
            cpu_time = if ($run.quality.cpu_seconds -ne $null) { [double]$run.quality.cpu_seconds } else { 0.0 }
        }
    }
    $chartJson = ConvertTo-Json $chartData -Depth 5
    [System.IO.File]::WriteAllText($ChartDataPath, $chartJson, [System.Text.UTF8Encoding]::new($false))
}
