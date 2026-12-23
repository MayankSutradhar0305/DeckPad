"""Installs or repairs the DeckPad Companion iconed Desktop shortcut (`DeckPad.lnk`)."""
import os
import subprocess
import sys

from .assets.generate_icons import ensure_assets


def get_desktop_dir() -> str:
    res = subprocess.run(
        ["powershell", "-NoProfile", "-Command", "[Environment]::GetFolderPath('Desktop')"],
        capture_output=True,
        text=True,
        timeout=5,
    )
    path = res.stdout.strip()
    if path and os.path.isdir(path):
        return path
    return os.path.join(os.path.expanduser("~"), "Desktop")


def find_pythonw() -> str:
    exe_dir = os.path.dirname(os.path.abspath(sys.executable))
    pyw = os.path.join(exe_dir, "pythonw.exe")
    if os.path.isfile(pyw):
        return pyw
    return sys.executable


def install_desktop_shortcut() -> str:
    ico_path, _, _ = ensure_assets()
    desktop = get_desktop_dir()
    lnk_path = os.path.join(desktop, "DeckPad.lnk")

    if getattr(sys, "frozen", False):
        target_path = os.path.abspath(sys.executable)
        arguments = ""
        work_dir = os.path.dirname(target_path)
    else:
        repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        target_path = find_pythonw()
        arguments = "-m companion.main"
        work_dir = repo_root

    ps_script = f"""
$ws = New-Object -ComObject WScript.Shell
$sc = $ws.CreateShortcut('{lnk_path.replace("'", "''")}')
$sc.TargetPath = '{target_path.replace("'", "''")}'
$sc.Arguments = '{arguments.replace("'", "''")}'
$sc.WorkingDirectory = '{work_dir.replace("'", "''")}'
$sc.IconLocation = '{ico_path.replace("'", "''")},0'
$sc.Description = 'DeckPad Companion (ON/OFF Control & Pairing)'
$sc.Save()
"""
    subprocess.run(
        ["powershell", "-NoProfile", "-Command", ps_script],
        check=True,
        capture_output=True,
        text=True,
    )
    return lnk_path


if __name__ == "__main__":
    print(install_desktop_shortcut())
