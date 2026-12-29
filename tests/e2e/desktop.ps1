# Vede e usa le finestre di Windows durante la prova, con UI Automation.
param([string]$Action, [string]$Path)
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
$A = [Windows.Automation.AutomationElement]
$children = [Windows.Automation.TreeScope]::Children
$descendants = [Windows.Automation.TreeScope]::Descendants
$ids = @(Get-Process argos, msedgewebview2 -ErrorAction SilentlyContinue | ForEach-Object Id)
$windows = @($A::RootElement.FindAll($children, [Windows.Automation.Condition]::TrueCondition) |
  Where-Object { $ids -contains $_.Current.ProcessId })

function Find($root, $id) {
  $root.FindFirst($descendants, (New-Object Windows.Automation.PropertyCondition $A::AutomationIdProperty, $id))
}
function WaitFor($block, $seconds = 15) {
  $end = (Get-Date).AddSeconds($seconds)
  while ((Get-Date) -lt $end) { $r = & $block; if ($r) { return $r }; Start-Sleep -Milliseconds 300 }
}
function Press($button) { $button.GetCurrentPattern([Windows.Automation.InvokePattern]::Pattern).Invoke() }
# Il dialogo può stare sotto la radice o sotto la finestra che lo ha aperto.
function Dialog {
  $class = New-Object Windows.Automation.PropertyCondition $A::ClassNameProperty, '#32770'
  foreach ($w in $A::RootElement.FindAll($children, [Windows.Automation.Condition]::TrueCondition)) {
    if ($ids -notcontains $w.Current.ProcessId) { continue }
    if ($w.Current.ClassName -eq '#32770') { return $w }
    $d = $w.FindFirst($children, $class)
    if ($d) { return $d }
  }
}

switch ($Action) {
  'windows' { $windows | Where-Object { -not $_.Current.IsOffscreen } | ForEach-Object { $_.Current.ClassName + '|' + $_.Current.Name } }
  'dialog?' { if (WaitFor { Dialog } 3) { 'aperto' } }
  'save' {
    $dialog = WaitFor { Dialog }
    if (-not $dialog) { 'nessun dialogo'; exit }
    $edit = WaitFor { Find $dialog '1001' }
    $edit.GetCurrentPattern([Windows.Automation.ValuePattern]::Pattern).SetValue($Path)
    $exists = Test-Path $Path
    $title = $dialog.Current.Name
    Press (Find $dialog '1')
    if ($exists) {
      $yes = WaitFor { Find $dialog 'CommandButton_6' }
      if ($yes) { Press $yes } else { 'nessuna conferma'; exit }
    }
    "ok $title"
  }
  'shot' {
    $b = [Windows.Forms.Screen]::PrimaryScreen.Bounds
    $i = New-Object Drawing.Bitmap $b.Width, $b.Height
    [Drawing.Graphics]::FromImage($i).CopyFromScreen(0, 0, 0, 0, $i.Size)
    $i.Save($Path)
  }
  'icon' {
    $i = New-Object Drawing.Bitmap 128, 128
    [Drawing.Graphics]::FromImage($i).Clear([Drawing.Color]::OrangeRed)
    $i.Save($Path)
  }
}
