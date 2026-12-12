import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import org.kde.kcmutils as KCM
import org.kde.plasma.plasma5support as P5S

KCM.SimpleKCM {
    id: page
    property alias cfg_url: urlField.text
    property string cfg_list
    property string cfg_file  // only set in widgets made before 1.5; picking a list replaces it
    property alias cfg_defaultWeeks: weeksBox.value
    property var lists: []
    property string status: ""
    readonly property string script: decodeURIComponent(String(Qt.resolvedUrl("../code/listy.py")).replace(/^file:\/\//, ""))

    // the lists and notes to pick from, from the server or the local folder
    function load() {
        const u = urlField.text.trim().replace(/\/+$/, "")
        lists = []
        if (!u) { status = ""; exec.connectSource("python3 '" + script.split("'").join("'\\''") + "' api lists"); return }
        status = i18n("Connecting…")
        const xhr = new XMLHttpRequest()
        xhr.onreadystatechange = function() {
            if (xhr.readyState !== XMLHttpRequest.DONE) return
            if (xhr.status === 200) {
                try { fill(JSON.parse(xhr.responseText)) } catch (e) { status = i18n("This doesn't look like a Listy server") }
            } else if (xhr.status === 403) {
                status = i18n("The server refused (403): add this host name to allowed_hosts in web.json")
            } else {
                status = xhr.status ? i18n("Can't reach the server (HTTP %1)", xhr.status) : i18n("Can't reach the server")
            }
        }
        xhr.open("GET", u + "/api/lists")
        xhr.send()
    }
    function fill(all) {
        lists = [{ id: "", title: i18n("First list") }].concat(all.map(l => ({ id: l.id, title: l.title })))
        status = ""
    }
    Component.onCompleted: load()

    P5S.DataSource {
        id: exec
        engine: "executable"
        connectedSources: []
        onNewData: (source, data) => {
            disconnectSource(source)
            try { page.fill(JSON.parse(data["stdout"]).body) } catch (e) { page.status = data["stderr"] }
        }
    }

    Kirigami.FormLayout {
        QQC2.TextField {
            id: urlField
            Kirigami.FormData.label: i18n("Listy server:")
            placeholderText: i18n("empty = this computer, e.g. http://myserver:8770")
            implicitWidth: Kirigami.Units.gridUnit * 18
            onEditingFinished: page.load()
        }
        QQC2.ComboBox {
            id: listBox
            Kirigami.FormData.label: i18n("List or note:")
            enabled: page.lists.length > 0
            model: page.lists
            textRole: "title"
            valueRole: "id"
            currentIndex: {
                const id = page.cfg_list || page.cfg_file.replace(/^.*\//, "").replace(/\.[^.]*$/, "")
                return page.lists.findIndex(l => l.id === id)
            }
            onActivated: { page.cfg_list = currentValue; page.cfg_file = "" }
        }
        QQC2.Label {
            visible: page.status.length > 0
            text: page.status
            color: Kirigami.Theme.negativeTextColor
            wrapMode: Text.Wrap
            Layout.maximumWidth: Kirigami.Units.gridUnit * 20
        }
        QQC2.SpinBox {
            id: weeksBox
            Kirigami.FormData.label: i18n("Default weeks:")
            from: 0
            to: 104
        }
    }
}
