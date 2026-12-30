#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Serial,
    [string]$Scenario = 'All',
    [switch]$Offline,
    [string]$ResultsDirectory
)
$ErrorActionPreference = 'Stop'
# Share the same exclusive locks, emulator checks, revision guard and cleanup as Pool restoration.
& (Join-Path $PSScriptRoot '../pool-restore/verify.ps1') -Serial $Serial -GalleryScenario $Scenario `
    -Offline:$Offline -ResultsDirectory $ResultsDirectory
