@echo off

echo "Run this script as ADMINISTRATOR"
echo "Pass the version number as a parameter e.g. create-distribution-windows-x64.bat 2.3.4"

SET APP_VERSION=%1
for /f "tokens=1 delims=-" %%a in ("%APP_VERSION%") do set JPACKAGE_VERSION=%%a
SET APP_TYPE="msi"

echo "> JAVA_HOME="%JAVA_HOME%

set DIR="%~dp0\"
echo "> Distribution directory="%DIR%
cd %DIR%

echo "> Building the Java runtime"
"%JAVA_HOME%\bin\jlink.exe" -p "%JAVA_HOME%\jmods" --add-modules java.desktop,java.logging,java.management,java.net.http,java.sql,java.xml,jdk.crypto.ec,jdk.crypto.mscapi,jdk.management --strip-debug --no-header-files --no-man-pages --strip-native-commands --vm=server --output "%JAVA_HOME%\runtime"

echo "> Creating the installer package"
"%JAVA_HOME%\bin\jpackage.exe" --input "..\..\build\dist" --main-jar "freerouting-executable.jar" --name "freerouting" --vendor "Andras Fuchs" --type %APP_TYPE% --runtime-image "%JAVA_HOME%\runtime" --app-version %JPACKAGE_VERSION% --win-per-user-install --win-menu --win-menu-group freerouting --license-file "..\..\LICENSE" --icon "..\..\assets\icon\freerouting_icon_256x256_v3.ico" --win-console --java-options "-Dlog4j2.disableJndi=true" || exit /b 1

move freerouting-%JPACKAGE_VERSION%.msi freerouting-%APP_VERSION%-windows-x64.msi || exit /b 1

:exit
