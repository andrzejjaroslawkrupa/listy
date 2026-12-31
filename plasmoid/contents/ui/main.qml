import QtQuick
import QtQml
import QtQuick.Layouts
import org.kde.plasma.plasmoid
import org.kde.plasma.core as PlasmaCore
import org.kde.plasma.components as PC3
import org.kde.plasma.extras as PlasmaExtras
import org.kde.plasma.plasma5support as P5S
import org.kde.kirigami as Kirigami

PlasmoidItem {
    id: root
    // server mode: with a listy-web URL set, the lists come over HTTP (e.g. Tailscale) instead of the local folder
    readonly property string url: String(Plasmoid.configuration.url || "").trim().replace(/\/+$/, "")
    readonly property bool remote: url.length > 0
    // which list or note to show (empty = the first); widgets set up before 1.5 have a file name instead
    readonly property string listId: Plasmoid.configuration.list
        || String(Plasmoid.configuration.file || "").replace(/^.*\//, "").replace(/\.[^.]*$/, "")
    property bool online: true
    property bool busy: false
    property string error: ""
    // while the widget is still being set up, "remote" and "exec" aren't ready yet; the timer does the first refresh
    property bool ready: false
    Component.onCompleted: ready = true
    onUrlChanged: if (ready) reset()
    onListIdChanged: { form = ""; error = ""; show() }
    // the widget ships its own copy of listy.py (contents/code), so it needs nothing else installed
    readonly property string script: decodeURIComponent(String(Qt.resolvedUrl("../code/listy.py")).replace(/^file:\/\//, ""))
    property var lists: []        // everything the server or folder has
    property var current: null    // the one shown here
    readonly property bool isNote: !!current && current.type === "note"
    readonly property bool dated: !!current && current.dated
    readonly property var items: current && !isNote ? current.items : []
    readonly property string title: current ? current.title : "Listy"
    property string form: ""      // "" = the list, "edit" = its settings / the note's text, "new" = new list or note
    property string rev: ""       // the version of a note that a save replaces
    property string lastJson: ""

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
    property int seq: 0
    // Runs a command in a DataSource of its own, deleted afterwards: a DataSource keeps the answer of every
    // command it ever ran, so a shared one makes plasmashell slower with each refresh.
    function run(cmd, done) { runner.createObject(root, { done: done || null }).connectSource(cmd + " #" + (++seq)) }
    // One web API call, over HTTP or (local folder) through listy.py; done(status, answer), status 0 = no answer.
    function api(path, data, done) {
        if (!url) {
            const cmd = "python3 " + q(script) + " api " + q(path) + (data ? " " + q(JSON.stringify(data)) : "")
            return run(cmd, done)
        }
        const xhr = new XMLHttpRequest()
        xhr.onreadystatechange = function() {
            if (xhr.readyState !== XMLHttpRequest.DONE) return
            let body = null
            try { body = JSON.parse(xhr.responseText) } catch (e) {}
            done(body ? xhr.status : 0, body)
        }
        xhr.open(data ? "POST" : "GET", url + "/api/" + path)
        if (data) {
            xhr.setRequestHeader("Content-Type", "application/json")
            xhr.setRequestHeader("X-Todo", "1")
            xhr.send(JSON.stringify(data))
        } else xhr.send()
    }
    function reset() { lastJson = ""; lists = []; current = null; form = ""; error = ""; online = true; busy = false; refresh() }
    function refresh() {
        if (busy) return  // previous request still waiting (server unreachable)
        busy = true
        const asked = url
        api("lists", null, (status, body) => {
            busy = false
            if (asked !== url) return
            online = status === 200
            if (online) apply(body)
        })
    }
    function apply(all) {
        const json = JSON.stringify(all)
        if (json === lastJson) return
        lastJson = json
        lists = all
        show()
    }
    function show() { current = (listId ? lists.find(l => l.id === listId) : lists[0]) || null }
    // sends a change and shows the new state; ok(answer) runs only if it worked
    function change(path, data, ok) {
        if (!online) return
        api(path, data, (status, body) => {
            if (!status) { online = false; return }
            if (body.lists) apply(body.lists)
            if (status === 200) { error = ""; if (ok) ok(body); return }
            if (status === 409) {  // changed elsewhere meanwhile; the fresh version is shown now
                if (form) { rev = current ? current.rev : ""; error = i18n("This was changed elsewhere meanwhile. Save again to replace that version with yours.") }
                return
            }
            error = path === "new" && status === 404 ? i18n("The server is too old for this: update Listy there") : String(body.error)
        })
    }
    function act(action, data, ok) { if (current) change(current.id + "/" + action, data, ok) }
    function pick(id) { Plasmoid.configuration.file = ""; Plasmoid.configuration.list = id }
    function raw(it) { return it.raw !== undefined ? it.raw : it.text }
    function toggle(it) { act("toggle", { line: it.line, text: raw(it) }) }
    function remove(it) { act("delete", { line: it.line, text: raw(it) }) }

    Component {
        id: runner
        P5S.DataSource {
            id: exec
            property var done: null
            engine: "executable"
            connectedSources: []
            onNewData: (source, data) => {
                disconnectSource(source)
                const done = exec.done
                exec.destroy()
                if (!done) return
                let out = null
                try { out = JSON.parse(data["stdout"]) } catch (e) { root.error = data["stderr"] || "listy.py" }
                done(out ? out.status : 0, out ? out.body : null)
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
            PC3.ToolButton {  // the title; click to switch to another list or make a new one
                Layout.fillWidth: true
                text: root.title
                onClicked: menu.popup(this, 0, height)
                contentItem: RowLayout {
                    PlasmaExtras.Heading { level: 2; text: root.title; elide: Text.ElideRight; Layout.fillWidth: true }
                    Kirigami.Icon { source: "arrow-down"; implicitWidth: Kirigami.Units.iconSizes.small; implicitHeight: implicitWidth }
                }
                PC3.ToolTip.text: i18n("Show another list or note, or make a new one"); PC3.ToolTip.visible: hovered
                PC3.Menu {
                    id: menu
                    Instantiator {  // (a Repeater would put the lists below the fixed items)
                        model: root.lists
                        onObjectAdded: (index, item) => menu.insertItem(index, item)
                        onObjectRemoved: (index, item) => menu.removeItem(item)
                        delegate: PC3.MenuItem {
                            required property var modelData
                            text: modelData.title
                            checkable: true
                            checked: !!root.current && root.current.id === modelData.id
                            onTriggered: root.pick(modelData.id)
                        }
                    }
                    PC3.MenuSeparator {}
                    PC3.MenuItem {
                        text: i18n("New list or note…")
                        icon.name: "list-add"
                        enabled: root.online
                        onTriggered: rep.openForm("new")
                    }
                }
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
                visible: !!root.current && !root.form
                icon.name: "document-edit"
                display: PC3.AbstractButton.IconOnly
                text: i18n("Edit")
                PC3.ToolTip.text: text; PC3.ToolTip.visible: hovered
                enabled: root.online
                onClicked: rep.openForm("edit")
            }
            PC3.ToolButton {
                visible: !root.isNote && !root.form && root.items.some(i => i.done)
                icon.name: "edit-clear-history"
                display: PC3.AbstractButton.IconOnly
                text: i18n("Remove done items")
                PC3.ToolTip.text: text; PC3.ToolTip.visible: hovered
                enabled: root.online
                onClicked: root.act("clear", {})
            }
            PC3.ToolButton {
                visible: root.remote || !!root.current
                icon.name: root.remote ? "internet-web-browser" : "document-open"
                display: PC3.AbstractButton.IconOnly
                text: root.remote ? i18n("Open the web page") : i18n("Open the file in an editor")
                PC3.ToolTip.text: text; PC3.ToolTip.visible: hovered
                onClicked: root.remote ? Qt.openUrlExternally(root.url)
                    : root.run('xdg-open "$(python3 ' + root.q(root.script) + " -l " + root.q(root.current.id) + ' path)"')
            }
        }

        PC3.Label {
            visible: root.error.length > 0
            text: root.error
            color: Kirigami.Theme.negativeTextColor
            wrapMode: Text.Wrap
            Layout.fillWidth: true
        }

        // form: a new list or note, or the settings of the one shown
        ColumnLayout {
            visible: root.form === "new"
            PC3.RadioButton { id: newList; text: i18n("List"); checked: true }
            PC3.RadioButton { id: newDated; text: i18n("List with dates") }
            PC3.RadioButton { id: newNote; text: i18n("Note") }
        }
        PC3.TextField {
            id: formTitle
            visible: !!root.form
            Layout.fillWidth: true
            placeholderText: i18n("Title")
            onAccepted: if (!formText.visible) rep.submitForm()
        }
        PC3.CheckBox { id: formDated; visible: root.form === "edit" && !root.isNote; text: i18n("Items have dates") }
        PC3.ScrollView {
            id: formText
            visible: root.form === "edit" ? root.isNote : root.form === "new" && newNote.checked
            Layout.fillWidth: true
            Layout.fillHeight: true
            PC3.TextArea { id: formArea; wrapMode: TextEdit.Wrap; textFormat: TextEdit.PlainText; placeholderText: i18n("Text") }
        }
        RowLayout {
            visible: !!root.form
            Layout.fillWidth: true
            PC3.Button {  // second click confirms
                property bool sure: false
                id: formDelete
                visible: root.form === "edit"
                icon.name: "edit-delete"
                text: sure ? i18n("Really delete?") : i18n("Delete")
                enabled: root.online
                onClicked: sure ? root.act("remove", { rev: root.isNote ? root.rev : "" }, () => { root.form = ""; root.pick("") }) : sure = true
            }
            Item { Layout.fillWidth: true }
            PC3.Button { text: i18n("Cancel"); onClicked: { root.error = ""; root.form = "" } }
            PC3.Button {
                text: root.form === "new" ? i18n("Create") : i18n("Save")
                icon.name: "document-save"
                enabled: root.online && formTitle.text.trim().length > 0
                onClicked: rep.submitForm()
            }
        }
        Item { visible: !!root.form && !formText.visible; Layout.fillHeight: true }

        PC3.ScrollView {
            visible: root.isNote && !root.form
            Layout.fillWidth: true
            Layout.fillHeight: true
            PC3.TextArea {
                readOnly: true
                wrapMode: TextEdit.Wrap
                textFormat: TextEdit.PlainText
                text: root.isNote ? root.current.text : ""
                placeholderText: i18n("Empty note")
            }
        }

        PC3.ScrollView {
            visible: !root.isNote && !root.form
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
                    height: modelData.kind === "task"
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
                    visible: list.count === 0
                    text: root.current ? i18n("Nothing to do") : !root.lists.length ? i18n("No lists yet") : i18n("This list is gone; click the title to pick another")
                }
            }
        }

        PC3.TextField {
            id: input
            visible: !!root.current && !root.isNote && !root.form
            Layout.fillWidth: true
            enabled: root.online
            placeholderText: root.dated ? i18n("Name (Enter = add)") : i18n("Add item and press Enter")
            onAccepted: rep.submit()
            onActiveFocusChanged: if (activeFocus && !text.length) startField.text = rep.today()
        }
        RowLayout {
            visible: root.dated && !root.form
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

        function openForm(what) {
            const edit = what === "edit"
            formTitle.text = edit ? root.current.title : ""
            formArea.text = edit && root.isNote ? root.current.text : ""
            formDated.checked = edit && root.dated
            formDelete.sure = false
            newList.checked = true
            root.rev = edit && root.isNote ? root.current.rev : ""
            root.error = ""
            root.form = what
            edit && root.isNote ? formArea.forceActiveFocus() : formTitle.forceActiveFocus()
        }
        function submitForm() {
            const title = formTitle.text.trim(), close = () => root.form = ""
            if (!title) return
            if (root.form === "new") {
                const type = newNote.checked ? "note" : newDated.checked ? "dated" : "list"
                root.change("new", { type: type, title: title, text: formArea.text }, d => { root.form = ""; root.pick(d.id) })
            } else if (root.isNote) root.act("save", { title: title, text: formArea.text, rev: root.rev }, close)
            else root.act("rename", { title: title, dated: formDated.checked }, close)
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
                root.act("add", { text: name + " @" + start + (weeksBox.value > 0 ? "+" + weeksBox.value + "w" : "") })
                startField.text = today()
                weeksBox.value = Plasmoid.configuration.defaultWeeks
            } else {
                root.act("add", { text: name })
            }
            input.text = ""
        }
    }
}
