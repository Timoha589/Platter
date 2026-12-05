param(
    [Parameter(Mandatory)] [int] $ParentId,
    [Parameter(Mandatory)] [string] $Msi,
    [Parameter(Mandatory)] [string] $Log,
    [string] $Exe
)

$ErrorActionPreference = 'Stop'
$labelsFile = Join-Path $PSScriptRoot 'labels.json'
$ownsSession = Test-Path -LiteralPath $labelsFile -PathType Leaf
try {
    Add-Type -AssemblyName PresentationFramework, PresentationCore, WindowsBase
    $labels = Get-Content -LiteralPath $labelsFile -Raw -Encoding UTF8 | ConvertFrom-Json
    $reader = [System.Xml.XmlReader]::Create((Join-Path $PSScriptRoot 'update-window.xaml'))
    try { $window = [Windows.Markup.XamlReader]::Load($reader) } finally { $reader.Dispose() }

    $animate = [Windows.SystemParameters]::ClientAreaAnimation
    $card = $window.Content
    if ($animate) {
        $card.Opacity = 0
        $card.RenderTransformOrigin = [Windows.Point]::new(0.5, 0.5)
        $card.RenderTransform = [Windows.Media.ScaleTransform]::new(0.97, 0.97)
    }

    $resourceUri = [Uri]::new($PSScriptRoot + [IO.Path]::DirectorySeparatorChar)
    $window.FontFamily = [Windows.Media.FontFamily]::new($resourceUri, './#Inter, Segoe UI')
    $mark = [Windows.Media.Imaging.BitmapImage]::new()
    $mark.BeginInit()
    $mark.CacheOption = [Windows.Media.Imaging.BitmapCacheOption]::OnLoad
    $mark.UriSource = [Uri]::new($resourceUri, 'platter-64.png')
    $mark.EndInit()
    $window.Icon = $mark
    $window.FindName('PlatterLogo').Source = $mark
    $window.FindName('ReleaseVersion').Text = $labels.version

    $title = $window.FindName('StatusTitle')
    $detail = $window.FindName('StatusDetail')
    $track = $window.FindName('ProgressTrack')
    $offset = $window.FindName('ProgressOffset')
    $actions = $window.FindName('Actions')
    $openButton = $window.FindName('OpenButton')
    $logButton = $window.FindName('LogButton')
    $closeButton = $window.FindName('CloseButton')
    $title.Text = $labels.installing
    $detail.Text = $labels.reopens
    $openButton.Content = $labels.open
    $logButton.Content = $labels.log
    $closeButton.Content = $labels.close

    $parent = Get-Process -Id $ParentId -ErrorAction SilentlyContinue
    $clock = [Diagnostics.Stopwatch]::new()
    $timer = [Windows.Threading.DispatcherTimer]::new()
    $timer.Interval = [TimeSpan]::FromMilliseconds(150)
    $script:installer = $null
    $script:finished = $false
    $script:closing = $false
    $script:allowClose = $false

    function Start-WindowMotion([double]$opacity, [double]$size, [string]$easing, [switch]$CloseAfter) {
        # Matches the dialogs in Platter. Start from the current frame if opening was interrupted.
        $duration = [Windows.Duration]::new([TimeSpan]::FromMilliseconds(180))
        $ease = [Windows.Media.Animation.CubicEase]::new()
        $ease.EasingMode = $easing
        $scale = $card.RenderTransform
        $fade = [Windows.Media.Animation.DoubleAnimation]::new($card.Opacity, $opacity, $duration)
        $resize = [Windows.Media.Animation.DoubleAnimation]::new($scale.ScaleX, $size, $duration)
        foreach ($transition in $fade, $resize) {
            $transition.EasingFunction = $ease
            $transition.FillBehavior = 'Stop'
        }
        if ($CloseAfter) {
            $fade.Add_Completed({
                $script:allowClose = $true
                $window.Close()
            })
        }
        $card.Opacity = $opacity
        $scale.ScaleX = $size
        $scale.ScaleY = $size
        $card.BeginAnimation([Windows.UIElement]::OpacityProperty, $fade)
        $scale.BeginAnimation([Windows.Media.ScaleTransform]::ScaleXProperty, $resize)
        $scale.BeginAnimation([Windows.Media.ScaleTransform]::ScaleYProperty, $resize)
    }

    function Show-Result($heading, $message, [switch] $CanOpen) {
        $script:finished = $true
        $timer.Stop()
        $offset.BeginAnimation([Windows.Media.TranslateTransform]::XProperty, $null)
        $track.Visibility = 'Collapsed'
        $title.Text = $heading
        $detail.Text = $message
        $actions.Visibility = 'Visible'
        if ($script:installer -and (Test-Path -LiteralPath $Log -PathType Leaf)) { $logButton.Visibility = 'Visible' }
        if ($CanOpen -and $Exe -and (Test-Path -LiteralPath $Exe -PathType Leaf)) { $openButton.Visibility = 'Visible' }
        [void]$closeButton.Focus()
    }

    $timer.Add_Tick({
        try {
            if ($null -eq $script:installer) {
                if ($parent -and !$parent.HasExited) {
                    if ($clock.Elapsed.TotalSeconds -ge 60) { Show-Result $labels.failed $labels.closeAndRetry }
                    return
                }
                $msiexec = Join-Path ([Environment]::SystemDirectory) 'msiexec.exe'
                $arguments = @('/i', ('"{0}"' -f $Msi), '/qn', '/norestart', '/l*v', ('"{0}"' -f $Log))
                $script:installer = Start-Process -FilePath $msiexec -ArgumentList $arguments -WindowStyle Hidden -PassThru
                return
            }
            if (!$script:installer.HasExited) { return }
            $code = $script:installer.ExitCode
            switch ($code) {
                0 {
                    if ($Exe) {
                        try { Start-Process -FilePath $Exe -WorkingDirectory (Split-Path -Parent $Exe) }
                        catch {
                            Write-Warning $_
                            Show-Result $labels.installed $labels.openFailed -CanOpen
                            return
                        }
                    }
                    $script:finished = $true
                    $timer.Stop()
                    $window.Close()
                }
                { $_ -in 1641, 3010 } { Show-Result $labels.installed $labels.restartWindows }
                default { Show-Result $labels.failed ($labels.errorCode -f $code) -CanOpen }
            }
        } catch {
            Write-Warning $_
            Show-Result $labels.failed $_.Exception.Message -CanOpen
        }
    })

    $window.Add_ContentRendered({
        if ($animate) {
            Start-WindowMotion 1 1 EaseOut
            $animation = [Windows.Media.Animation.DoubleAnimation]::new(-104, $track.ActualWidth, [Windows.Duration]::new([TimeSpan]::FromSeconds(1.7)))
            $animation.RepeatBehavior = [Windows.Media.Animation.RepeatBehavior]::Forever
            $offset.BeginAnimation([Windows.Media.TranslateTransform]::XProperty, $animation)
        } else {
            $offset.X = ($track.ActualWidth - 104) / 2
        }
        [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'ready'), '')
        $clock.Start()
        $timer.Start()
    })
    $window.FindName('Header').Add_MouseLeftButtonDown({ if ($_.LeftButton -eq 'Pressed') { $window.DragMove() } })
    $window.Add_Closing({
        param($sender, $eventArgs)
        if (!$script:finished) { $eventArgs.Cancel = $true; return }
        if (!$animate -or $script:allowClose) { return }
        $eventArgs.Cancel = $true
        if ($script:closing) { return }
        $script:closing = $true
        $card.IsEnabled = $false
        Start-WindowMotion 0 0.97 EaseIn -CloseAfter
    })
    $closeButton.Add_Click({ $window.Close() })
    $openButton.Add_Click({
        try { Start-Process -FilePath $Exe -WorkingDirectory (Split-Path -Parent $Exe); $window.Close() }
        catch { Write-Warning $_; $detail.Text = $labels.openFailed }
    })
    $logButton.Add_Click({
        try { Start-Process -FilePath $Log }
        catch { Write-Warning $_ }
    })
    [void]$window.ShowDialog()
} finally {
    if ($ownsSession) {
        foreach ($file in 'apply-update.ps1', 'update-window.xaml', 'labels.json', 'ready', 'platter-64.png', 'inter_regular.ttf', 'inter_semi_bold.ttf') {
            Remove-Item -LiteralPath (Join-Path $PSScriptRoot $file) -ErrorAction SilentlyContinue
        }
        try { [IO.Directory]::Delete($PSScriptRoot) } catch [IO.IOException] { }
    }
}
