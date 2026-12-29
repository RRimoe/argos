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
Add-Type @"
using System; using System.Runtime.InteropServices;
public class Win { [DllImport("user32.dll", CharSet = CharSet.Unicode)]
  public static extern IntPtr SendMessage(IntPtr h, int m, IntPtr w, string l);
  [DllImport("user32.dll")] public static extern IntPtr PostMessage(IntPtr h, int m, IntPtr w, IntPtr l); }
"@
function Send($element, $message, $w = 0, $text = $null) {
  [void][Win]::SendMessage([IntPtr]$element.Current.NativeWindowHandle, $message, [IntPtr]$w, $text)
}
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
  'windows' { $windows | Where-Object { $_.Current.ClassName -eq 'Tauri Window' } | ForEach-Object { $_.Current.Name + $(if ($_.Current.IsOffscreen) { ' (nascosta)' }) } }
  'dialog?' { if (WaitFor { Dialog } 3) { 'aperto' } }
  'save' {
    $dialog = WaitFor { Dialog }
    if (-not $dialog) { 'nessun dialogo'; exit }
    $edit = WaitFor { Find $dialog '1001' }
    Send $edit 0x000C 0 $Path # WM_SETTEXT
    $exists = Test-Path $Path
    $title = $dialog.Current.Name
    $button = Find $dialog '1'
    [void][Win]::PostMessage([IntPtr]$button.Current.NativeWindowHandle, 0x00F5, [IntPtr]0, [IntPtr]0) # BM_CLICK
    if ($exists) {
      $class = New-Object Windows.Automation.PropertyCondition $A::ClassNameProperty, '#32770'
      $confirm = WaitFor { $dialog.FindFirst($descendants, $class) }
      if ($confirm) { Send $confirm 0x0466 6 } else { 'nessuna conferma'; exit } # TDM_CLICK_BUTTON, Sì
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
