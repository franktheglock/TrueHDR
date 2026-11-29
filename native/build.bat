@echo off
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2019\BuildTools\VC\Auxiliary\Build\vcvars64.bat" > nul
cd /d "%~dp0"
cl /nologo /O2 /std:c++17 /EHsc /LD ^
   /I"C:\Program Files\Microsoft\jdk-25.0.3.9-hotspot\include" ^
   /I"C:\Program Files\Microsoft\jdk-25.0.3.9-hotspot\include\win32" ^
   hdr_dxgi_bridge.cpp /Fe:hdr_dxgi_bridge.dll
if errorlevel 1 exit /b 1
if not exist "..\mod\src\main\resources\natives\windows\x64" mkdir "..\mod\src\main\resources\natives\windows\x64"
copy /Y hdr_dxgi_bridge.dll "..\mod\src\main\resources\natives\windows\x64\hdr_dxgi_bridge.dll" > nul
del /Q hdr_dxgi_bridge.obj hdr_dxgi_bridge.exp hdr_dxgi_bridge.lib test_hdr_bridge.exe test_hdr_bridge.obj test_hdr_bridge.exp test_hdr_bridge.lib 2>nul
echo Built and copied hdr_dxgi_bridge.dll successfully.
