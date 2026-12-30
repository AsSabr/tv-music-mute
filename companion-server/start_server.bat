@echo off
title TV MusicMute LAN Companion Server
cd /d "%~dp0"
echo Starting TV MusicMute Server on ws://0.0.0.0:8765/ws ...
echo Use your PC local IP address (ipconfig) in the TV app Settings!
python server.py --host 0.0.0.0 --port 8765 --backend auto
pause
