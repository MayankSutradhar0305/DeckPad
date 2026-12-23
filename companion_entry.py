"""Standalone entrypoint for PyInstaller packaging of DeckPad Windows Companion."""
import sys
from companion.main import main

if __name__ == "__main__":
    sys.exit(main())
