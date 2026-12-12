# EDA Integrations

Freerouting integrates seamlessly with many popular EDA tools and PCB design software packages.

## [KiCad](https://www.kicad.org/)

Freerouting v2.7 integrates with **KiCad 9 / 10 / 11+** over KiCad's native Protobuf IPC API (`kipy`), bundling the native `freerouting-cli` daemon (no Java prerequisite, no DSN/SES round-trip, and live canvas previews).

For full Stable & SNAPSHOT installation, setup, and issue-reporting instructions, see [`integrations/KiCad/README.md`](../integrations/KiCad/README.md).

## [Autodesk Fusion](https://www.autodesk.com/products/fusion-360/overview)

Freerouting v2.7 integrates with **Autodesk Fusion Electronics** via a Python Add-In bundling the native `freerouting-cli` daemon and Shared Web UI (`925 × 970` companion window).

For full Stable & SNAPSHOT installation, setup, and issue-reporting instructions, see [`integrations/AutodeskFusion/README.md`](../integrations/AutodeskFusion/README.md).

## [Altium Designer](https://www.altium.com/altium-designer)

Freerouting v2.7 integrates with **Altium Designer 24–26** via a `.NET 8` DXP extension (`Freerouting.Altium.Extension`) with a 1-click Windows installer (`Install.cmd`), Windows Named Pipe daemon communication, and the Shared Web UI.

For full Stable & SNAPSHOT installation, setup, and issue-reporting instructions, see [`integrations/Altium/README.md`](../integrations/Altium/README.md).

## [Target 3001!](https://ibfriedrich.com/)

1) Freerouting is accessible directly from the GUI menu in Actions / Automatisms and assistants / Autorouter / Freerouting autorouter...
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/integrations/Target3001!/Target3001_Step1_OpenFreeroutingDialogWindow.png" alt="Open Freerouting dialog window" title="Open Freerouting dialog window" align="center">

2) There you can select the signals (=nets) to be routed
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/integrations/Target3001!/Target3001_Step2_SignalSelection.png" alt="If no special signal is selected, all signals are affected" title="If no special signal is selected, all signals are affected" align="center">

3) Next you can influence the algorithm
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/integrations/Target3001!/Target3001_Step3_InstallFreeroutingAndJava.png" alt="Most users have to install FreeRouting once, some will also have to install Java first" title="Most users have to install FreeRouting once, some will also have to install Java first" align="center">

4) They will get the Freerouting installer from https://github.com/freerouting/freerouting/releases/
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/integrations/Target3001!/Target3001_Step4_SelectLayers.png" alt="Select layers and their functions" title="Select layers and their functions" align="center">

5) Normally the user does not have to change the settings and can click directly on the [Start] button. So then it is a one-click solution. After the creation of the session file SES, Target automatically asks, if the results shall be used
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/integrations/Target3001!/Target3001_Step5_AcceptSES.png" alt="Accept results from SES file" title="Accept results from SES file" align="center">

6) The tracks and vias are imported immediately into the TARGET project file
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/integrations/Target3001!/Target3001_Step6_ResultsImported.png" alt="Results are imported" title="Results are imported" align="center">

## [pcb-rnd](http://www.repo.hu/projects/pcb-rnd)

### Using the standalone Freerouting application

1) Download the latest `freerouting-<version>.jar` file from the [Releases](https://github.com/freerouting/freerouting/releases) page.
2) Start pcb-rnd and load your layout.
3) Export the layout as Specctra DSN (File / Export... / Specctra DSN).
4) Start Freerouting by running the downloaded JAR file, click "Open Your Own Design", and select the exported `.dsn` file.
5) Run the autorouter.
6) When finished, export the results as a Specctra session file (File / Export Specctra Session File) to generate a `.ses` file.
7) Return to pcb-rnd and import the results (File / Import autorouted dsn/ses file...). Track widths and clearances are based on the selected route style.

### Using Freerouting directly from within pcb-rnd

1) Download the latest `freerouting-<version>-linux-x64.zip` from the [Releases](https://github.com/freerouting/freerouting/releases) page.
2) Unzip it and rename the directory to `freerouting.net` (default location: `/opt/freerouting.net`).
3) In pcb-rnd, verify this directory in (File / Preferences / Config Tree / Plugins / ar_extern / freerouting_net...).
4) Load your layout.
5) Open the external autorouter dialog via (Connect / Automatic Routing / External autorouter...).
6) Select the `freerouting.net` tab and click "Route".
7) Inspect the autorouted board back in pcb-rnd.
