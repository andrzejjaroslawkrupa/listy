#!/bin/bash
# Translations of the Plasma widget (gettext). Run after changing any i18n() text:
#   translate/build.sh        refresh template.pot, merge it into every <lang>.po, compile the .mo files
# To add a language: cp template.pot xx.po, translate it, run this script.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"
DOMAIN=plasma_applet_$(python3 -c 'import json; print(json.load(open("../metadata.json"))["KPlugin"]["Id"])')
xgettext --from-code=UTF-8 -L JavaScript -C --sort-by-file --package-name=listy-plasmoid \
  -ki18n:1 -ki18nc:1c,2 -ki18np:1,2 -ki18ncp:1c,2,3 \
  -o template.pot ../contents/ui/*.qml ../contents/config/*.qml
# no creation date: CI re-runs this script and checks nothing changed
sed -i -e "s/charset=CHARSET/charset=UTF-8/" -e '/^"POT-Creation-Date:/d' template.pot
for po in *.po; do
  [ -e "$po" ] || continue
  lang=${po%.po}
  msgmerge -q --backup=none --no-fuzzy-matching -U "$po" template.pot
  sed -i '/^"POT-Creation-Date:/d' "$po"
  mkdir -p "../contents/locale/$lang/LC_MESSAGES"
  msgfmt --check -o "../contents/locale/$lang/LC_MESSAGES/$DOMAIN.mo" "$po"
done
