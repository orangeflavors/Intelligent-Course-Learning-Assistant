@echo off
chcp 936 >nul 2>nul
setlocal EnableExtensions
title 知课 ICLA - 面向课程学习的智能回答与知识检索系统

cd /d "%~dp0"

if not exist "release\icla.jar" (
  echo.
  echo  [!] 未找到 release\icla.jar。
  echo      请先运行 scripts\build.ps1 构建，或使用完整交付包。
  echo.
  pause
  exit /b 1
)

set "JAVA_EXE="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE (
  for /f "delims=" %%J in ('where java 2^>nul') do if not defined JAVA_EXE set "JAVA_EXE=%%J"
)
if not defined JAVA_EXE if exist "E:\Java\jdk-21\bin\java.exe" set "JAVA_EXE=E:\Java\jdk-21\bin\java.exe"
if not defined JAVA_EXE if exist "C:\Program Files\Java\jdk-21\bin\java.exe" set "JAVA_EXE=C:\Program Files\Java\jdk-21\bin\java.exe"

if not defined JAVA_EXE (
  echo.
  echo  [!] 未检测到 Java 21 或更高版本。请安装 JDK 21，并把 java 加入 PATH，或设置 JAVA_HOME。
  echo.
  pause
  exit /b 1
)

if not defined ICLA_PORT set "ICLA_PORT=8090"
if not defined ICLA_DATA_DIR set "ICLA_DATA_DIR=%CD%\data"

echo.
echo  ================================================================
echo    知课 ICLA · 面向课程学习的智能回答与知识检索系统
echo  ================================================================
echo.
echo    访问地址:  http://127.0.0.1:%ICLA_PORT%/
echo    数据目录:  %ICLA_DATA_DIR%
echo.
echo    演示账号:  student / teacher / admin    密码均为 Study123!
echo    演示邀请码:  JK25-QF02-J0V9  （加入《人工智能导论》）
echo    首次启动会自动载入演示课程与资料，无需联网或额外数据库。
echo    请保持本窗口开启；按 Ctrl+C 可停止服务。
echo.
echo  ----------------------------------------------------------------
echo.

"%JAVA_EXE%" -jar "release\icla.jar"
set "EXIT_CODE=%ERRORLEVEL%"

echo.
if not "%EXIT_CODE%"=="0" (
  echo  [!] 服务异常退出（退出码 %EXIT_CODE%）。请查看上方日志；常见原因是端口被占用。
  echo      可先执行 set ICLA_PORT=8091 再重新运行本脚本。
)
pause
exit /b %EXIT_CODE%
