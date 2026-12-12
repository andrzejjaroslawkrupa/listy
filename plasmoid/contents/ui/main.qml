import QtQuick
import QtCore
import QtQuick.Layouts
import org.kde.plasma.plasmoid
import org.kde.plasma.core as PlasmaCore
import org.kde.plasma.components as PC3
import org.kde.plasma.extras as PlasmaExtras
import org.kde.plasma.plasma5support as P5S
import org.kde.kirigami as Kirigami

PlasmoidItem {
    id: root
    readonly property string home: String(StandardPaths.writableLocation(StandardPaths.HomeLocation)).replace(/^file:\/\//, "")
    // server mode: with a listy-web URL set, the list comes over HTTP (e.g. Tailscale) instead of a local file
    readonly property string url: String(Plasmoid.configuration.url || "").trim().replace(/\/+$/, "")
    readonly property bool remote: url.length > 0
    readonly property string listId: Plasmoid.configuration.list || ""
    property bool online: true
    property bool busy: false
    property bool serverDated: false
    // a plain text note instead of a list (server mode): {title, text, rev, ...}
    property var note: null
    property bool editing: false
    property string noteRev: ""  // the version a save replaces
    property string error: ""
    onUrlChanged: reset()
    onListIdChanged: reset()
    readonly property string file: Plasmoid.configuration.file || (home + "/todo.md")
    // the widget ships its own copy of listy.py (contents/code), so it needs nothing else installed
    readonly property string script: decodeURIComponent(String(Qt.resolvedUrl("../code/listy.py")).replace(/^file:\/\//, ""))
    readonly property string tool: "LISTY_FILE=" + q(file) + " python3 " + q(script)
    onFileChanged: reset()
    readonly property bool dated: remote ? serverDated : Plasmoid.configuration.dated
    property var items: []
    readonly property string title: (items.length && items[0].kind === "title") ? items[0].text : i18n("Todo")
    property string lastJson: ""
    property int seq: 0

    preferredRepresentation: fullRepresentation
    Plasmoid.backgroundHints: PlasmaCore.Types.DefaultBackground | PlasmaCore.Types.ConfigurableBackground

    // "start 10.10.2026 · +6 weeks"; servers older than the neutral fields only send Polish text
    function dmy(iso) { return iso.split("-").reverse().join(".") }
    function spanText(it) {
        return it.spanUnit === "w" ? i18ncp("waiting period", "%1 week", "%1 weeks", it.spanN)
                                   : i18ncp("waiting period", "%1 day", "%1 days", it.spanN)
    }
    function startLine(it) {
        return it.start ? i18nc("start date · waiting period", "start %1 · +%2", dmy(it.start), spanText(it))
                        : "start " + it.startText + " · +" + it.span
    }
    function fromText(it) { return it.start ? dmy(it.start) + " + " + spanText(it) : (it.from || "") }
    function esc(s) { return String(s || "").replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;") }
    function q(s) { return "'" + String(s).split("'").join("'\\''") + "'" }
    function run(args) {
        seq++
        exec.connectSource(tool + " " + args + " #" + seq)
    }
    function reset() { lastJson = ""; items = []; note = null; editing = false; error = ""; online = true; refresh() }
    function refresh() {
        if (!remote) return exec.connectSource(tool + " json")
        if (busy) return  // previous request still waiting (server unreachable)
        busy = true
        const xhr = new XMLHttpRequest()
        xhr.onreadystatechange = function() {
            if (xhr.readyState !== XMLHttpRequest.DONE) return
            busy = false
            try {
                if (xhr.status !== 200) throw xhr.status
                applyRemote(JSON.parse(xhr.responseText))
                online = true
            } catch (e) { online = false }
        }
        xhr.open("GET", url + "/api/lists")
        xhr.send()
    }
    function applyRemote(lists) {
        const l = listId ? lists.find(x => x.id === listId) : lists[0]
        if (!l) { error = "No list \"" + listId + "\" on the server"; return }
        if (error.startsWith("No list")) error = ""
        serverDated = !!l.dated
        const json = JSON.stringify(l)
        if (json === lastJson) return
        lastJson = json
        note = l.type === "note" ? l : null
        items = [{ kind: "title", text: l.title }].concat(l.items)
    }
    function post(action, body) {
        if (!online) return
        const xhr = new XMLHttpRequest()
        xhr.onreadystatechange = function() {
            if (xhr.readyState !== XMLHttpRequest.DONE) return
            try {
                const d = JSON.parse(xhr.responseText)
                if (d.lists) applyRemote(d.lists)
                error = (xhr.status === 409 || !d.error) ? "" : String(d.error)  // 409: changed meanwhile, fresh data shown
            } catch (e) { online = false }
        }
        xhr.open("POST", url + "/api/" + encodeURIComponent(listId || (lastJson ? JSON.parse(lastJson).id : "")) + "/" + action)
        xhr.setRequestHeader("Content-Type", "application/json")
        xhr.setRequestHeader("X-Todo", "1")
        xhr.send(JSON.stringify(body))
    }
    // refused once (409) if the note changed elsewhere since editing started; saving again replaces that version
    function saveNote(text) {
        if (!online || !note) return
        const xhr = new XMLHttpRequest()
        xhr.onreadystatechange = function() {
            if (xhr.readyState !== XMLHttpRequest.DONE) return
            try {
                const d = JSON.parse(xhr.responseText)
                if (xhr.status === 200) editing = false
                if (d.lists) applyRemote(d.lists)
                if (xhr.status === 409) noteRev = note.rev
                error = xhr.status === 200 ? "" : xhr.status === 409
                    ? i18n("This note was changed elsewhere meanwhile. Save again to replace that version with yours.")
                    : String(d.error)
            } catch (e) { online = false }
        }
        xhr.open("POST", url + "/api/" + encodeURIComponent(note.id) + "/save")
        xhr.setRequestHeader("Content-Type", "application/json")
        xhr.setRequestHeader("X-Todo", "1")
        xhr.send(JSON.stringify({ title: note.title, text: text, rev: noteRev }))
    }
    function raw(it) { return it.raw !== undefined ? it.raw : it.text }
    function toggle(it) { remote ? post("toggle", { line: it.line, text: raw(it) }) : run("toggle-line " + it.line) }
    function remove(it) { remote ? post("delete", { line: it.line, text: raw(it) }) : run("rm-line " + it.line) }
    function clearDone() { remote ? post("clear", {}) : run("clear") }
    function add(text) { remote ? post("add", { text: text }) : run("add " + q(text)) }

    P5S.DataSource {
        id: exec
        engine: "executable"
        connectedSources: []
        onNewData: (source, data) => {
            disconnectSource(source)
            if (source === root.tool + " json") {
                const out = data["stdout"]
                if (out && out !== root.lastJson) {
                    root.lastJson = out
                    try { root.items = JSON.parse(out) } catch (e) {}
                }
            } else {
                root.refresh()
            }
        }
    }

    Timer { interval: root.remote ? 3000 : 2000; running: true; repeat: true; triggeredOnStart: true; onTriggered: root.refresh() }

    fullRepresentation: ColumnLayout {
        id: rep
        Layout.minimumWidth: Kirigami.Units.gridUnit * 14
        Layout.minimumHeight: Kirigami.Units.gridUnit * 10
        Layout.preferredWidth: Kirigami.Units.gridUnit * 20
        Layout.preferredHeight: Kirigami.Units.gridUnit * 26
        spacing: Kirigami.Units.smallSpacing

        RowLayout {
            Layout.fillWidth: true
            PlasmaExtras.Heading {
                level: 2
                text: root.title
                Layout.fillWidth: true
            }
            PC3.Label {
                visible: root.remote && !root.online
                text: i18n("offline")
                color: Kirigami.Theme.negativeTextColor
                PC3.ToolTip.text: i18n("Server unreachable, showing the last known list (read-only)")
                PC3.ToolTip.visible: offHover.hovered
                HoverHandler { id: offHover }
            }
            PC3.ToolButton {
                visible: !!root.note && !root.editing
                icon.name: "document-edit"
                display: PC3.AbstractButton.IconOnly
                text: i18n("Edit")
                PC3.ToolTip.text: text; PC3.ToolTip.visible: hovered
                enabled: root.online
                onClicked: { root.noteRev = root.note.rev; root.editing = true; noteArea.forceActiveFocus() }
            }
            PC3.ToolButton {
                visible: !root.note
                icon.name: "edit-clear-history"
                display: PC3.AbstractButton.IconOnly
                text: i18n("Remove done items")
                PC3.ToolTip.text: text; PC3.ToolTip.visible: hovered
                enabled: !root.remote || root.online
                onClicked: root.clearDone()
            }
            PC3.ToolButton {
                icon.name: root.remote ? "internet-web-browser" : "document-edit"
                display: PC3.AbstractButton.IconOnly
                text: root.remote ? i18n("Open the web page") : i18n("Open the list file in an editor")
                PC3.ToolTip.text: text; PC3.ToolTip.visible: hovered
                onClicked: Qt.openUrlExternally(root.remote ? root.url : "file://" + root.file)
            }
        }

        PC3.Label {
            visible: root.error.length > 0
            text: root.error
            color: Kirigami.Theme.negativeTextColor
            wrapMode: Text.Wrap
            Layout.fillWidth: true
        }

        PC3.ScrollView {
            visible: !!root.note
            Layout.fillWidth: true
            Layout.fillHeight: true
            PC3.TextArea {
                id: noteArea
                readOnly: !root.editing
                wrapMode: TextEdit.Wrap
                textFormat: TextEdit.PlainText
                // while editing, the text typed here is left alone
                function load() { if (!root.editing) text = root.note ? root.note.text : "" }
                Component.onCompleted: load()
                Connections {
                    target: root
                    function onNoteChanged() { noteArea.load() }
                    function onEditingChanged() { noteArea.load() }
                }
            }
        }
        RowLayout {
            visible: !!root.note && root.editing
            Layout.fillWidth: true
            Item { Layout.fillWidth: true }
            PC3.Button { text: i18n("Cancel"); onClicked: { root.error = ""; root.editing = false } }
            PC3.Button { text: i18n("Save"); icon.name: "document-save"; enabled: root.online; onClicked: root.saveNote(noteArea.text) }
        }

        PC3.ScrollView {
            visible: !root.note
            Layout.fillWidth: true
            Layout.fillHeight: true
            ListView {
                id: list
                model: root.items
                clip: true
                spacing: 2
                delegate: Item {
                    id: row
                    required property var modelData
                    width: list.width
                    visible: modelData.kind !== "title"
                    height: modelData.kind === "title" ? 0 : modelData.kind === "task"
                            ? Math.max(cb.implicitHeight, label.implicitHeight) + 2
                            : label.implicitHeight + (modelData.kind === "heading" ? Kirigami.Units.smallSpacing * 3 : 4)
                    HoverHandler { id: hover }

                    PC3.CheckBox {
                        id: cb
                        visible: row.modelData.kind === "task"
                        anchors.left: parent.left
                        anchors.top: parent.top
                        checked: !!row.modelData.done
                        onClicked: root.toggle(row.modelData)
                    }
                    PC3.Label {
                        id: label
                        anchors.left: row.modelData.kind === "task" ? cb.right : parent.left
                        anchors.right: pill.left
                        anchors.rightMargin: pill.width > 0 ? Kirigami.Units.smallSpacing : 0
                        anchors.bottom: row.modelData.kind === "heading" ? parent.bottom : undefined
                        anchors.top: row.modelData.kind === "task" ? parent.top : undefined
                        topPadding: row.modelData.kind === "task" ? Math.max(0, (cb.implicitHeight - fm.height) / 2) : 0
                        FontMetrics { id: fm; font: label.font }
                        textFormat: Text.StyledText
                        text: root.esc(row.modelData.text) + (row.modelData.start || row.modelData.startText
                              ? "<br><small>" + root.esc(root.startLine(row.modelData)) + "</small>" : "")
                        wrapMode: Text.Wrap
                        font.bold: row.modelData.kind === "heading"
                        font.strikeout: !!row.modelData.done
                        opacity: row.modelData.done ? 0.5 : (row.modelData.kind === "text" ? 0.8 : 1)
                        TapHandler {
                            enabled: row.modelData.kind === "task"
                            onTapped: root.toggle(row.modelData)
                        }
                    }
                    Rectangle {
                        id: pill
                        readonly property bool has: row.modelData.kind === "task" && !!row.modelData.dueText
                        readonly property string st: row.modelData.done ? "done" : (row.modelData.status || "")
                        anchors.right: del.left
                        y: Math.max(0, (cb.implicitHeight - height) / 2)
                        width: has ? dueLabel.implicitWidth + Kirigami.Units.smallSpacing * 3 : 0
                        height: dueLabel.implicitHeight + 2
                        visible: has
                        radius: height / 2
                        color: st === "green" ? "#2e9d4f" : st === "yellow" ? "#d9a514" : st === "red" ? "#d64545"
                             : Qt.rgba(Kirigami.Theme.textColor.r, Kirigami.Theme.textColor.g, Kirigami.Theme.textColor.b, 0.15)
                        PC3.Label {
                            id: dueLabel
                            anchors.centerIn: parent
                            text: row.modelData.dueText || ""
                            font.pointSize: Kirigami.Theme.smallFont.pointSize
                            font.bold: pill.st === "green" || pill.st === "yellow" || pill.st === "red"
                            color: pill.st === "yellow" ? "#1f1a00" : (pill.st === "green" || pill.st === "red") ? "white" : Kirigami.Theme.textColor
                            opacity: pill.st === "done" ? 0.5 : 1
                        }
                        HoverHandler { id: pillHover }
                        PC3.ToolTip.text: root.fromText(row.modelData) ? root.fromText(row.modelData) + " = " + row.modelData.dueText : row.modelData.dueText || ""
                        PC3.ToolTip.visible: pillHover.hovered && !!root.fromText(row.modelData)
                    }
                    PC3.ToolButton {
                        id: del
                        anchors.right: parent.right
                        anchors.top: parent.top
                        width: row.modelData.kind === "task" ? implicitWidth : 0
                        visible: row.modelData.kind === "task" && hover.hovered
                        icon.name: "edit-delete-remove"
                        display: PC3.AbstractButton.IconOnly
                        text: i18n("Delete")
                        onClicked: root.remove(row.modelData)
                    }
                }
                PlasmaExtras.PlaceholderMessage {
                    anchors.centerIn: parent
                    width: parent.width - Kirigami.Units.gridUnit * 2
                    visible: list.count === 0 || (list.count === 1 && root.items[0].kind === "title")
                    text: i18n("Nothing to do")
                }
            }
        }

        PC3.TextField {
            id: input
            visible: !root.note
            Layout.fillWidth: true
            enabled: !root.remote || root.online
            placeholderText: root.dated ? i18n("Name (Enter = add)") : i18n("Add item and press Enter")
            onAccepted: rep.submit()
            onActiveFocusChanged: if (activeFocus && !text.length) startField.text = rep.today()
        }
        RowLayout {
            visible: root.dated && !root.note
            Layout.fillWidth: true
            PC3.Label { text: i18n("Start") }
            PC3.TextField {
                id: startField
                Layout.preferredWidth: Kirigami.Units.gridUnit * 6
                text: rep.today()
                placeholderText: i18nc("date format hint, keep the order day.month.year", "dd.mm.yyyy")
                color: rep.parseDate(text) ? Kirigami.Theme.textColor : Kirigami.Theme.negativeTextColor
                onAccepted: rep.submit()
            }
            PC3.Label { text: "+" }
            PC3.SpinBox {
                id: weeksBox
                from: 0; to: 104
                value: Plasmoid.configuration.defaultWeeks
                editable: true
            }
            PC3.Label { text: i18nc("weeks, short", "wk"); Layout.fillWidth: true }
            PC3.Button {
                text: i18n("Add")
                icon.name: "list-add"
                enabled: input.text.trim().length > 0 && !!rep.parseDate(startField.text)
                onClicked: rep.submit()
            }
        }

        function pad(n) { return (n < 10 ? "0" : "") + n }
        function today() { const d = new Date(); return pad(d.getDate()) + "." + pad(d.getMonth() + 1) + "." + d.getFullYear() }
        function parseDate(t) {  // dd.mm.yyyy or dd.mm.yy -> "dd.mm.yyyy" or ""
            const m = String(t).trim().match(/^(\d{1,2})\.(\d{1,2})\.(\d{2}|\d{4})$/)
            if (!m) return ""
            let y = +m[3]; if (y < 100) y += 2000
            const d = new Date(y, +m[2] - 1, +m[1])
            if (d.getFullYear() !== y || d.getMonth() !== +m[2] - 1 || d.getDate() !== +m[1]) return ""
            return pad(+m[1]) + "." + pad(+m[2]) + "." + y
        }
        function submit() {
            const name = input.text.trim()
            if (!name.length) return
            if (root.dated) {
                const start = parseDate(startField.text)
                if (!start) return
                root.add(name + " @" + start + (weeksBox.value > 0 ? "+" + weeksBox.value + "w" : ""))
                startField.text = today()
                weeksBox.value = Plasmoid.configuration.defaultWeeks
            } else {
                root.add(name)
            }
            input.text = ""
        }
    }
}
