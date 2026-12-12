#!/bin/bash
# One-off: the Plasma widget's id changed from local.desktoptodo to io.github.listy (the project was renamed
# to Listy). Install the new widget first (kpackagetool6 -t Plasma/Applet -i listy.plasmoid), then run this:
# it replaces every old widget on the desktop with a new one at the same place and size, with the same settings.
set -euo pipefail
QDBUS=$(command -v qdbus6 || command -v qdbus)
"$QDBUS" org.kde.plasmashell /PlasmaShell org.kde.PlasmaShell.evaluateScript '
var keys = ["url", "list", "file", "dated", "defaultWeeks"];
var moved = 0;
desktops().forEach(function (d) {
    d.widgets("local.desktoptodo").forEach(function (old) {
        var g = old.geometry;
        old.currentConfigGroup = ["General"];
        var cfg = {};
        keys.forEach(function (k) { cfg[k] = old.readConfig(k); });
        var w = d.addWidget("io.github.listy", g.x, g.y, g.width, g.height);
        w.currentConfigGroup = ["General"];
        keys.forEach(function (k) { if (cfg[k] !== undefined && cfg[k] !== null && cfg[k] !== "") w.writeConfig(k, cfg[k]); });
        w.reloadConfig();
        old.remove();
        moved++;
    });
});
print("replaced " + moved + " widget(s)");
'
