# Vede e usa le finestre di Windows durante la prova, con UI Automation.
param([string]$Action, [string]$Path)
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
$A = [Windows.Automation.AutomationElement]
$children = [Windows.Automation.TreeScope]::Children
$descendants = [Windows.Automation.TreeScope]::Descendants
$ids = @(Get-Process argos*, msedgewebview2 -ErrorAction SilentlyContinue | ForEach-Object Id)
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
public class Win {
  delegate bool Each(IntPtr h, IntPtr p);
  [StructLayout(LayoutKind.Sequential)] struct Rect { public int L, T, R, B; }
  [DllImport("user32.dll")] static extern bool EnumWindows(Each e, IntPtr p);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out Rect r);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, System.Text.StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] static extern IntPtr GetMenu(IntPtr h);
  [DllImport("user32.dll")] static extern int GetMenuItemCount(IntPtr m);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetMenuString(IntPtr m, int i, System.Text.StringBuilder s, int n, int f);
  [DllImport("user32.dll")] static extern bool GetMenuItemRect(IntPtr h, IntPtr m, int i, out Rect r);
  public static string Menu(IntPtr h, string name, bool click) {
    IntPtr menu = GetMenu(h); string all = "";
    for (int i = 0; i < GetMenuItemCount(menu); i++) {
      var s = new System.Text.StringBuilder(200); GetMenuString(menu, i, s, 200, 0x400);
      all += "[" + s + "]";
      if (s.ToString() != name) continue;
      if (click) {
        Rect r; GetMenuItemRect(h, menu, i, out r);
        SetCursorPos((r.L + r.R) / 2, (r.T + r.B) / 2);
        mouse_event(2, 0, 0, 0, IntPtr.Zero); mouse_event(4, 0, 0, 0, IntPtr.Zero);
      }
      return "ok";
    }
    return "voci: " + all;
  }
  public static string Watch(string exe, int ms) {
    var seen = new System.Collections.Generic.Dictionary<IntPtr, string>();
    var log = new System.Text.StringBuilder(); bool started = false;
    var clock = System.Diagnostics.Stopwatch.StartNew();
    while (clock.ElapsedMilliseconds < ms) {
      EnumWindows((h, p) => {
        string now = "";
        if (IsWindowVisible(h)) {
          Rect r; GetWindowRect(h, out r);
          var c = new System.Text.StringBuilder(200); GetClassName(h, c, 200);
          now = c + " " + (r.R - r.L) + "x" + (r.B - r.T);
        }
        string old; seen.TryGetValue(h, out old);
        if (now != (old ?? "")) { seen[h] = now; if (started) log.AppendLine(clock.ElapsedMilliseconds + " " + h + " " + (now == "" ? "sparita" : now)); }
        return true;
      }, IntPtr.Zero);
      if (!started) { started = true; System.Diagnostics.Process.Start(exe, "--app prova-uno"); }
      System.Threading.Thread.Sleep(2);
    }
    return log.ToString();
  }
  [DllImport("user32.dll", CharSet = CharSet.Unicode)]
  public static extern IntPtr SendMessage(IntPtr h, int m, IntPtr w, string l);
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(int f, int x, int y, int d, IntPtr e);
  [DllImport("user32.dll")] public static extern IntPtr PostMessage(IntPtr h, int m, IntPtr w, IntPtr l); }
"@
function Send($element, $message, $w = 0, $text = $null) {
  [void][Win]::SendMessage([IntPtr]$element.Current.NativeWindowHandle, $message, [IntPtr]$w, $text)
}
function Click($element) {
  $r = $element.Current.BoundingRectangle
  [void][Win]::SetCursorPos($r.X + $r.Width / 2, $r.Y + $r.Height / 2)
  [Win]::mouse_event(2, 0, 0, 0, [IntPtr]0); [Win]::mouse_event(4, 0, 0, 0, [IntPtr]0)
  Start-Sleep -Milliseconds 300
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

$main = $windows | Where-Object { $_.Current.ClassName -eq 'Tauri Window' } | Select-Object -First 1
$window = if ($main) { [IntPtr]$main.Current.NativeWindowHandle } else { [IntPtr]::Zero }

switch ($Action) {
  'windows' { $windows | Where-Object { $_.Current.ClassName -eq 'Tauri Window' } | ForEach-Object { $_.Current.Name + $(if ($_.Current.IsOffscreen) { ' (nascosta)' }) } }
  'handle' { ($windows | Where-Object { $_.Current.ClassName -eq 'Tauri Window' })[0].Current.NativeWindowHandle }
  'close-others' {
    $windows | Where-Object { $_.Current.ClassName -eq 'Tauri Window' -and "$($_.Current.NativeWindowHandle)" -ne $Path } |
      ForEach-Object { [void][Win]::PostMessage([IntPtr]$_.Current.NativeWindowHandle, 0x0010, [IntPtr]0, [IntPtr]0) } # WM_CLOSE
  }
  # La barra in alto, letta da Windows: nella pagina può esserci un testo uguale.
  'menu' { [Win]::Menu($window, $Path, $true) }
  'find' { [Win]::Menu($window, $Path, $false) }
  'cancel' {
    $dialog = WaitFor { Dialog }
    if (-not $dialog) { 'nessun dialogo'; exit }
    [void][Win]::PostMessage([IntPtr]$dialog.Current.NativeWindowHandle, 0x0010, [IntPtr]0, [IntPtr]0) # WM_CLOSE
    'ok'
  }
  'yes' {
    $dialog = WaitFor { Dialog }
    if (-not $dialog) { 'nessun dialogo'; exit }
    $title = $dialog.Current.Name
    Send $dialog 0x0111 6 # WM_COMMAND, Sì
    "ok $title"
  }
  'save' {
    $dialog = WaitFor { Dialog }
    if (-not $dialog) { 'nessun dialogo'; exit }
    # Anche la barra dell'indirizzo ha id 1001: serve quella di classe Edit.
    $isName = New-Object Windows.Automation.AndCondition @(
      (New-Object Windows.Automation.PropertyCondition $A::AutomationIdProperty, '1001'),
      (New-Object Windows.Automation.PropertyCondition $A::ClassNameProperty, 'Edit'))
    $edit = WaitFor { $dialog.FindFirst($descendants, $isName) }
    if (-not $edit) { 'campo del nome non trovato'; exit }
    $exists = Test-Path $Path
    $title = $dialog.Current.Name
    # Con la tastiera: il dialogo ignora un testo impostato via messaggio.
    Click $edit
    # Incollato, non scritto: battendo un tasto alla volta se ne può perdere uno.
    [Windows.Forms.Clipboard]::SetText($Path)
    [Windows.Forms.SendKeys]::SendWait('^a')
    [Windows.Forms.SendKeys]::SendWait('^v')
    Start-Sleep -Milliseconds 300
    [Windows.Forms.SendKeys]::SendWait('{ENTER}')
    if ($exists) {
      $class = New-Object Windows.Automation.PropertyCondition $A::ClassNameProperty, '#32770'
      $confirm = WaitFor { $dialog.FindFirst($descendants, $class) }
      if ($confirm) { Send $confirm 0x0466 6 } else { 'nessuna conferma'; exit } # TDM_CLICK_BUTTON, Sì
    }
    "ok $title"
  }
  'maximize' {
    [void][Win]::ShowWindow([IntPtr]($windows | Where-Object { $_.Current.ClassName -eq 'Tauri Window' })[0].Current.NativeWindowHandle, 3)
  }
  # Apre una piattaforma e scrive ogni finestra che compare o cambia misura.
  'watch' { [Win]::Watch($Path, 7000) }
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
